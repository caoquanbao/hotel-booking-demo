# FINAL REPORT

Branch `refactor/production-grade`, milestones M0–M16. Final review date: 2026-12-19. This report covers what changed, how
each requirement was checked, and what is still missing. **The system is not production-ready.** It is a tested
portfolio backend that runs locally and in CI. Section 6 lists what a real deployment still needs.

Requirement-by-requirement evidence is in [ACCEPTANCE_MATRIX.md](ACCEPTANCE_MATRIX.md). The comparison with the
original code is in [FEATURE_PARITY.md](FEATURE_PARITY.md). This report summarises both. The status words are the
matrix's: VERIFIED, IMPLEMENTED_NOT_VERIFIED, PARTIAL, BLOCKED, MISSING.

## 1. Final regression (M16)

| Check | Command | Result |
|---|---|---|
| Java build + all tests (Testcontainers MySQL 8.4, Redis 7, RabbitMQ 3.13) | `mvn -B clean verify` | BUILD SUCCESS. Tests: platform-common 3, Auth 24, Booking 47, Renter 22, Gateway 6. Total 102, 0 failures, 0 skipped. Run on the M15 code; M16 changes no Java code |
| Notification tests (incl. RabbitMQ + Redis containers) | `npm test` | 37 passed (9 suites) |
| Notification lint | `npm run lint` (ESLint 9) | 0 problems |
| Runtime dependency audit | `npm audit --omit=dev` | 0 vulnerabilities. 18 moderate remain in dev-only test tooling |
| Fresh stack | `docker compose --profile observability down -v`, rebuild all images, `up --wait` | all containers healthy |
| End to end through the gateway | `scripts/smoke-test.sh` | 18/18 |
| Dependency outages | `scripts/failure-injection.sh` | 16/16 |
| Crashes, restarts, duplicates, poison events, 2 instances | `scripts/resilience-test.sh` | 23/23 |
| Telemetry actually collected | `scripts/observability-check.sh` | 13/13 after two check fixes (no product change): the check now waits for the next scrape after a container restart, and it drives one booking + payment first, because circuit-breaker and Notification series only exist after traffic |
| GitHub Actions | `.github/workflows/ci.yml`, 4 jobs | M11–M13 green. M14 failed in failure injection, which exposed ARC-20 (fixed in M15). M15: everything passed except the new observability step (timing, fixed in M16). Section 1.1 |

### 1.1 CI runs on the backup branch

| Commit | Java | Node | Static checks | Stack (smoke, failure, resilience, observability) |
|---|---|---|---|---|
| 978d04c (M13) | pass | pass | — | pass |
| 15426b5 (M14) | pass | pass | pass | **fail**: F1, a 503 on payment while RabbitMQ was down. Root cause ARC-20 |
| 4bc3ec1 (M15) | pass | pass | pass | smoke, failure injection (ARC-20 fixed) and resilience pass; the new observability step failed because the just-recreated gateway was still marked down before its next scrape, the same timing seen locally and fixed in M16 |
| a87cc28 (M16) | pass | pass | pass | smoke, failure injection and resilience pass; observability failed: no `resilience4j_circuitbreaker_state` series on a gateway with no traffic yet. The check now creates traffic first. Reproduced and passing locally on a freshly restarted stack |
| M16 follow-up | | | | result reported in the thread |

### 1.2 Coverage (JaCoCo line / branch, Jest)

| Module | Line | Branch |
|---|---|---|
| Auth | 80.3 % | 58.7 % |
| Booking | 85.1 % | 63.7 % |
| Renter | 89.4 % | 70.4 % |
| Gateway | 96.5 % | 62.5 % |
| platform-common (own tests only; mostly exercised through the services) | 21.9 % | 16.7 % |
| Notification | 93.2 % | 78.5 % |

## 2. Acceptance criteria (summary of ACCEPTANCE_MATRIX §1)

| Status | Criteria |
|---|---|
| VERIFIED (21) | 1 no open P0 · 2 no negative rooms · 3 no overselling · 4 no partial reservation · 5 expiry releases once · 6 callbacks authenticated + idempotent · 7 notification failure loses nothing · 8 wallet never negative · 9 no double deduction · 10 ledger reconciles · 11 no duplicate payout · 12 DB ownership · 13 no cross-DB access · 14 Flyway · 15 gateway · 16 retry + DLQ · 17 outbox + consumer idempotency · 18 authn/authz · 19 compose · 20 CI · 23 real results |
| PARTIAL (2) | 21 metrics and tracing: HTTP traces only; the RabbitMQ hop and Notification are not traced (ARC-19). 24 no feature lost: every feature is present, but Google login cannot be tested without credentials |
| IMPLEMENTED_NOT_VERIFIED (2) | 22 README/diagrams match code (manual review); 25 limits stated (this report) |

Owner requests of 2026-12-19:

| Request | Status | Evidence |
|---|---|---|
| Daily budget reset | VERIFIED | `DailyBudgetTest` (3), resilience R5 |
| Refund policy | VERIFIED | `RefundIntegrationTest` (6), `RefundPolicyUnitTest` (5) |
| Advanced tests | VERIFIED | `AdvancedConcurrencyTest` (4), resilience R1–R5 |
| 10k benchmark | VERIFIED | BENCHMARK.md §3 |
| Code review | VERIFIED | ARC-12…20 fixed with regression tests |
| Architecture verification | PARTIAL | async tracing missing |
| Matrix, parity, reports | delivered | documents |

## 3. What changed

**Security.** These original holes are closed:

- clients could mark any booking paid
- Renter and Notification had no authentication
- clients chose their own ad click price
- OTP and password failure counters rolled back
- the dev seed reset passwords in every profile
- tokens and KYC numbers were logged

The fixes are RS256/JWKS everywhere with audience-separated service tokens, signed callbacks, server-side auction
prices, persisted lockouts, encrypted KYC, and redacted logs (ADR-0010).

**Correctness.** Inventory, booking state, payments, refunds, the wallet and payouts use conditional updates and database
constraints instead of read-then-write logic. The master task's concurrency scenarios A–E are automated, plus 1,000
requests competing for 10 rooms and 100 duplicate callbacks.

**Business rules decided by the owner (M11).**

- Campaign daily budgets reset per business day in Asia/Ho_Chi_Minh, with no rollover (ADR-0012).
- A configurable demo refund policy, with a `refunds` audit table (ADR-0011).

**Architecture.**

- One shared database with conflicting schemas became a database per service, migrated with Flyway.
- HTTP calls inside transactions became outbox → RabbitMQ (with DLQs) → idempotent consumers.
- A gateway with Resilience4j circuit breakers is the only public entry point.

**Operations.**

- Non-root images with memory limits and a compose stack with healthchecks.
- Prometheus, Grafana, OTel and Jaeger, with runbooks for every alert, backups and the legacy-migration plan.
- CI that tests the whole stack, including crashes and the telemetry.

**Performance.** Measured on the same machine, 10k-hotel dataset (BENCHMARK.md):

- search went from 1.6 to 82.5 req/s at 1k hotels (M8) and from 8.0 to 17.8 req/s at 10k room types per city (M13)
- the auction went from 63.9 to 236.3 req/s
- booking holds run at 527.5 req/s, with 0 errors in every run

## 4. Defects found by running things (not by reading)

| Found by | Defect | Fixed in |
|---|---|---|
| Running the compose stack | Notification's consumer was disabled by default, so requests piled up | M7 |
| Building images | stale `target/classes` resources leaked into a jar | M7 |
| RabbitMQ boot definitions | importing definitions at boot drops the default user | M7 |
| Benchmark | search scanned the whole inventory table (3–14 s per request) | M8 |
| Event catalogue | `payment.refund_required` reached nobody | M9 |
| SIGKILL restart test | the gateway cached the old container IP for 10 min (ARC-12) | M12 |
| 10k benchmark | auction did a full scan per request (no usable index, ARC-15); MySQL buffer pool too small | M13 |
| Review + test | the outbox gave up on events after about 1 h of broker outage (ARC-17) | M14 |
| 10k benchmark | JVMs without a memory limit (ARC-18) | M14 |
| CI failure-injection run | during a broker outage, relay gap locks blocked every booking and payment (ARC-20) | M15 |

## 5. Not verified, partial or blocked (from ACCEPTANCE_MATRIX §4)

- **BLOCKED** (needs something outside the repo):
  - real MoMo/VNPay integration and payment reconciliation
  - refund execution through a provider API
  - Google login (no client id/secret)
- **MISSING**:
  - automated migration of data from the original shared schema (plan only: `docs/runbooks/legacy-data-migration.md`)
  - trace propagation across RabbitMQ and in the Node service
- **PARTIAL**:
  - Maven dependency scanning (only npm is audited in CI)
  - deadlock handling relies on lock ordering plus client retry, with no server retry
  - click-fraud protection is limited to single-use impressions and rate limits
  - payout reconciliation against bank statements
  - benchmark has no pool-usage numbers
  - gateway end-to-end covers the main flow, while OTP, refresh, review and payout are tested per service
  - no Java static analyser
  - no Redis metrics
  - no Alertmanager routing

## 6. Not production-ready: what is missing

1. **Payments are mocked.** There is no provider sandbox, no refund API and no reconciliation against provider reports. Refunds are computed and audited; paying them is a manual ops task triggered by an alert.
2. **Money movement is manual.** Payout transfers are recorded by an admin, or simulated in dev. KYC bank verification is mocked or decided by an admin.
3. **Keys and secrets.**
   - There is no JWT key rotation or KYC re-encryption procedure.
   - Secrets come from `.env`, not from a secret manager.
4. **Single-node infrastructure.**
   - One MySQL (three schemas) with logical backups only. The procedure was exercised once; there is no PITR, and RPO/RTO are not defined.
   - Single RabbitMQ and Redis nodes, with one shared RabbitMQ user.
   - No TLS.
5. **Observability gaps.**
   - Asynchronous hops are not traced.
   - Alerts are not routed anywhere.
   - There is no log aggregation.
6. **Events without consumers.** `booking.created`, `booking.expired`, `booking.payment_failed` and `payment.refund_required` are published for future consumers and dropped as unroutable today.
7. **Scale limits measured, not solved.**
   - Search cost grows with the size of the city (17.8 req/s at 10k room types in one city).
   - Payment-callback throughput was not load-tested.
   - Multiple instances were run only for Renter (2 instances, resilience R5).
8. **Code quality.**
   - Branch coverage is 58–64 % in Auth and Booking.
   - The 18 moderate vulnerabilities in dev-only npm tooling remain.

## 7. Where to look

| Document | Contents |
|---|---|
| README.md | quick start and demo |
| ACCEPTANCE_MATRIX.md | every requirement with evidence |
| FEATURE_PARITY.md | comparison with the original |
| docs/diagrams.md, ARCHITECTURE.md | design, including ERDs and sequences |
| docs/adr/ | 16 decisions with trade-offs |
| AUDIT.md | every finding with its status |
| PROGRESS.md | milestone history and decisions |
| BENCHMARK.md | measurements |
| docs/runbooks/ | operations, backup/restore, legacy migration |
| docs/INTERVIEW_GUIDE.md | presenting the project |
| docs/PR_DESCRIPTION.md | ready-to-use pull request text (no PR has been opened) |
