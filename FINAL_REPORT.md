# FINAL REPORT

Branch `refactor/production-grade`, milestones M0–M10, review date 2026-12-18. This report covers what was changed,
how each acceptance criterion was checked, and what is still missing. **The system is not production-ready.** It is a
well-tested portfolio backend that runs locally. Section 5 lists what a real deployment still needs.

Status words used below:

- **Verified**: checked end to end on the running stack, or in CI.
- **Tested**: covered by automated tests that pass.
- **Implemented**: present in code and reviewed, without a dedicated test.
- **Partial**: some of the criterion holds; the gap is stated.

## 1. Final regression (M10, same commit as this report)

| Check | Command | Result |
|---|---|---|
| Java build + all tests (Testcontainers MySQL 8.4, Redis, RabbitMQ) | `mvn -B clean verify` | BUILD SUCCESS: Auth 23, Booking 31, Renter 18, Gateway 5 tests, 0 failures |
| Notification tests (incl. RabbitMQ + Redis containers) | `npm test` | 36 passed |
| Runtime dependency audit | `npm audit --omit=dev` | 0 vulnerabilities (18 moderate remain in dev-only test tooling) |
| Fresh stack | `docker compose down -v && docker compose up -d --wait` | all 8 containers healthy |
| End-to-end through the gateway | `scripts/smoke-test.sh` | 18/18 |
| Dependency outages | `scripts/failure-injection.sh` | 16/16 |
| Refund alert end to end | cancel a paid booking through the gateway | `REFUND_REQUIRED` (Telegram, dry-run) and `BOOKING_CANCELLED` (e-mail, dry-run) delivered by Notification |
| CI on GitHub | `.github/workflows/ci.yml` | M7 run green on all three jobs (tests, Node tests + audit, images + smoke). Later pushes add failure injection to the same job. |

Line / branch coverage:

| Module | Line | Branch |
|---|---|---|
| Auth | 80.3 % | 58.7 % |
| Booking | 83.9 % | 59.1 % |
| Renter | 89.2 % | 70.2 % |
| Gateway | 95.4 % | 66.7 % |
| Notification | 93.1 % | 78.0 % |

`platform-common` has no tests of its own; it is exercised through the services.

## 2. Acceptance criteria

| # | Criterion | Status | Evidence |
|---|---|---|---|
| 1 | No verified, unhandled P0 | Verified | All 11 P0 findings in AUDIT.md are fixed and tested; each has a regression test (e.g. `forgedOrTamperedCallbacksChangeNothing`, `otpFailuresArePersistedAndTriggerCooldown`, `devSeedIsNotActiveOutsideDevProfile`, `clickChargesTheAuctionPriceExactlyOnce`) |
| 2 | No negative room quantity | Tested | Request validation (`rooms` 1–100) + DB `CHECK (0 <= reserved_rooms <= total_rooms)`; `invalidRequestsAreRejectedWithoutTouchingInventory` |
| 3 | No overselling under concurrency | Verified | `ConcurrencyTest` scenario A; k6: 200 attempts / 50 VUs for 10 rooms → exactly 10 bookings, `reserved_rooms = 10` (BENCHMARK.md §2) |
| 4 | No partial reservation | Tested | One conditional UPDATE, `updated == nights` or rollback; `partialAvailabilityReservesNothing` |
| 5 | Expired booking releases inventory exactly once | Tested | `expiredHoldReleasesRoomsAndLatePaymentNeedsRefund` (second expiry is a no-op), `ConcurrencyTest` scenarios C and D |
| 6 | Payment callback authenticated and idempotent | Tested + Verified | HMAC verification, amount checks, `forgedOrTamperedCallbacksChangeNothing`, `signedCallbackWithWrongAmountIsRejected`, scenario B; smoke test: second callback → `DUPLICATE` |
| 7 | Notification failure never loses a paid booking | Verified | Outbox in the same transaction; failure injection F1 (RabbitMQ down) and F2 (Notification down): payment commits, messages delivered after recovery |
| 8 | Wallet never negative | Tested | DB `CHECK (balance >= 0)` + conditional UPDATE; `concurrentClicksNeverOverdrawTheWallet` |
| 9 | No double deduction | Tested + Verified | Single-use impression (`clicked_at IS NULL`) + unique ledger reference; `clickChargesTheAuctionPriceExactlyOnce`; smoke test |
| 10 | Ledger reconcilable | Tested | Every balance change has one `wallet_ledger` row (`FUND`, `CLICK_CHARGE`) with a unique reference; concurrent-click test checks the ledger count and sum against the balance |
| 11 | No duplicate payout | Tested | `payout_lines.booking_id` primary key, DB lock on the job, `INSERT … WHERE NOT EXISTS`; `payoutUsesBookingSnapshotAndPaysEachBookingOnce` |
| 12 | Clear DB ownership | Implemented | ADR-0001; table ownership in ARCHITECTURE.md §2.1 and docs/diagrams.md §7 |
| 13 | No cross-service DB access | Verified | No cross-schema queries in code; in compose each service's MySQL user has privileges only on its own schema (`infra/mysql/init`), so a cross read would fail |
| 14 | Flyway works | Verified | Every integration test and every fresh compose start migrates an empty schema; Hibernate `ddl-auto=validate` in Auth/Booking |
| 15 | Gateway works | Tested + Verified | `GatewayIntegrationTest` (5); smoke test runs entirely through :8000; 429 observed after the login burst |
| 16 | RabbitMQ retry and DLQ work | Tested + Verified | Java: `poisonMessageGoesToDeadLetterQueue`; Node: retry-to-success, permanent failure → DLQ, poison → DLQ (Testcontainers); DLQ replay runbook exercised on the stack |
| 17 | Outbox + consumer idempotency tested | Tested | `readModelsAreIdempotentAndOrderTolerant`, `userRegisteredEventBuildsReviewerProfileIdempotently`, Node duplicate across two instances → one send |
| 18 | AuthN/AuthZ on every service | Tested | JWKS resource servers in Booking/Renter, service-token auth in Notification, edge check in the gateway; ownership tests (`ownerCreatesFundedCampaignAndOthersCannotTouchIt`, `customerSeesOnlyOwnBookings`, `ownerSyncsInventoryAndOthersCannot`, `logoutRequiresAuthentication…`) |
| 19 | Compose starts the system | Verified | Fresh `up --wait` locally and in CI; healthchecks on every service |
| 20 | Valid CI | Verified | GitHub Actions run on the backup branch passed all jobs |
| 21 | Metrics and traces observable | Partial | Prometheus scrapes all Java services, the gateway and RabbitMQ; 6 alert rules; Grafana dashboard; Jaeger shows gateway → service traces. Gaps: Notification exposes no metrics; alerts are not routed anywhere |
| 22 | README/diagrams match code | Verified (manual) | M9: names copied from code, migrations and topology files; demo commands run against the stack; ARCHITECTURE §2 rewritten |
| 23 | Real test and benchmark results | Verified | Numbers in this report, PROGRESS.md and BENCHMARK.md come from actual runs; nothing estimated is presented as measured |
| 24 | No business feature lost | Implemented (reviewed) | All original features are present. Deliberate behaviour changes are recorded in PROGRESS.md "Decisions": e.g. `customerEmail` ignored in favour of the account e-mail, partner sync moved to Booking, Google login behind an optional profile, payouts paid only through an admin-confirmed transfer |
| 25 | Production-readiness limits stated | Done | Section 5 below; docs/runbooks/deployment.md |

## 3. What changed, in one paragraph per area

**Security.** The original code had these holes:

- anyone could mark any booking paid
- Renter and Notification were unauthenticated
- clients chose their own ad click price
- the OTP and password failure counters were rolled back on every failure
- a dev seed reset demo passwords in every profile
- tokens and KYC numbers were logged

These are all fixed:

- RS256/JWKS everywhere, with audience-separated service tokens (ADR-0010)
- signed payment callbacks
- the auction prices clicks on the server
- persisted lockouts
- the dev seed is restricted to the dev profile
- KYC is encrypted, and logs are redacted (12 invariants in CLAUDE.md)

**Correctness.** Inventory, booking state, payments and the wallet now rely on conditional updates and database
constraints rather than read-then-write logic. Concurrency scenarios A–E are automated.

**Architecture.** The services moved from one shared database with conflicting schemas to a database per service
with Flyway. Synchronous HTTP inside transactions was replaced by an outbox, RabbitMQ with DLQs, and idempotent
consumers. A gateway is now the only public entry point.

**Operations.** The project now has:

- non-root images
- a compose stack with healthchecks and a pre-declared topology
- Prometheus/Grafana/OTel/Jaeger
- runbooks for each alert
- CI that tests the whole stack

**Performance.** A search query that scanned the whole inventory table was rewritten: about 50× the throughput on
the same machine, with identical results (BENCHMARK.md).

## 4. Defects found by running things (not by reading)

| Found by | Defect | Fixed in |
|---|---|---|
| Running the compose stack | Notification's RabbitMQ consumer was disabled by default, so notification requests piled up | M7 |
| Building images | stale `target/classes` resources (an old `application.properties`) leaked into a jar | M7 (always `mvn clean package`) |
| RabbitMQ boot-time definitions | importing a definitions file at boot drops the default user | M7 (`rabbitmq-init` HTTP import) |
| Benchmark with a realistic dataset | search took 3–14 s (full inventory scan per request) | M8 |
| Writing the event catalogue | `payment.refund_required` reached nobody: refunds owed were invisible | M9 (`REFUND_REQUIRED` ops alert) |

## 5. Not production-ready: what is missing

1. **Payments are mocked.** There is no MoMo/VNPay sandbox integration, no refund API and no daily reconciliation against provider reports. Refunds are a manual ops task triggered by an alert.
2. **Money movement is manual.** Payout transfers are recorded by an admin, or simulated in dev. Bank verification for KYC is mocked or manual.
3. **Keys and secrets.**
   - There is no JWT key rotation procedure, and no re-encryption job to rotate the KYC key.
   - Secrets come from `.env`, not from a secret manager.
4. **Single-node infrastructure.**
   - One MySQL instance (three schemas) with no backups or point-in-time recovery.
   - Single RabbitMQ and Redis nodes, one shared RabbitMQ user.
   - No TLS anywhere inside or in front of the stack.
5. **Observability gaps.**
   - No metrics from Notification.
   - Alertmanager routing and paging are missing.
   - There is no log aggregation.
6. **Events without consumers.** `booking.created`, `booking.expired`, `booking.payment_failed` and `payment.refund_required` are published but have no queue, so RabbitMQ drops them as unroutable (the relay logs a warning).
7. **Not measured.**
   - Payment-callback throughput, auction latency and gateway overhead.
   - Datasets beyond 1k hotels / 100k bookings.
   - Behaviour with multiple instances of each service. The design allows it (DB locks for jobs, Redis rate limits, idempotent consumers), but it was not run.
8. **Open business questions** (PROGRESS.md): does an ad campaign's `dailyBudget` reset every day, and what is the refund policy for cancelling a confirmed booking (the mock flow assumes a full refund)?
9. **Remaining code-quality items.**
   - Branch coverage is about 60 % in Auth and Booking.
   - `platform-common` has no direct tests.
   - The 18 moderate vulnerabilities in dev-only npm tooling remain.

## 6. Where to look

- README.md: quick start and demo
- docs/diagrams.md and ARCHITECTURE.md: design
- docs/adr/: decisions and trade-offs
- AUDIT.md: every finding with its status
- PROGRESS.md: milestone history and decisions
- BENCHMARK.md: measurements
- docs/runbooks/: operations
- docs/INTERVIEW_GUIDE.md: presenting the project
