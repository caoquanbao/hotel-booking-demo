# PROGRESS

Last updated: 2026-12-19. Branch `refactor/production-grade` (backup push target `claude/project-thread-joovo2`, approved by owner).

## Milestone status

| Milestone | Status | Commit | Notes |
|-----------|--------|--------|-------|
| M0 Audit & baseline | done | M0 commit | AUDIT.md §5 holds the baseline |
| M1 Structure | done | M1 commit | parent POM, platform-common, package rename, dead code removed |
| M2 Auth: data + hardening | done | M2 commit | auth_db + Flyway, RS256/JWKS, OTP/lockout, refresh rotation, outbox e-mails, 23 tests |
| M3 Booking correctness | done | M3 commit | booking_db, inventory, payments, partner sync, search, reviews, 31 tests |
| M4 Renter / wallet / ads / payout | done | M4 commit | renter_db, read models, wallet ledger, GSP auction, payouts, encrypted KYC, 18 tests |
| M5 Messaging & Notification | done | M5 commit | RabbitMQ consumer, Redis idempotency, retry queue + DLQ, JWKS service auth, escaped templates, 35 tests |
| M6 API Gateway | done | M6 commit | Spring Cloud Gateway 5: routes, edge JWT, Redis rate limits, CORS/headers, 5 tests |
| M7 Docker / CI / observability | done | M7 commit | images, compose (db user per service, pre-declared topology), Prometheus/Grafana/OTel/Jaeger, CI, runbooks, 18-check smoke test |
| M8 Tests & benchmark | done | M8 commit | failure injection (16 checks), k6 search + contention, search query fix (~50× throughput), coverage |
| M9 Docs | done | M9 commit | README, docs/diagrams.md, ARCHITECTURE §2 rewritten to match code, INTERVIEW_GUIDE, refund alert gap fixed |
| M10 Final review | done | M10 commit | full regression green; FINAL_REPORT.md with the 25 criteria and production gaps |
| M16 Final regression + delivery | done | M16 commit | fresh stack: smoke 18, failure 16, resilience 23, observability 13; Java 102 + Node 37 tests; FINAL_REPORT, README, ARCHITECTURE, INTERVIEW_GUIDE updated; PR text in docs/PR_DESCRIPTION.md (no PR opened) |
| M15 Acceptance matrix + feature parity | done | M15 commit | ACCEPTANCE_MATRIX.md, FEATURE_PARITY.md, ERDs + 5 sequence diagrams, backup/restore + legacy-migration runbooks, ADR-0014–0016, OpenAPI tests, observability check (12) in CI; ARC-20 fixed (broker outage blocked bookings) |
| M14 Architecture verification + review | done | M14 commit | gateway circuit breakers (Resilience4j, ADR-0013), Notification metrics, ESLint/gitleaks/shellcheck/promtool in CI, outbox never abandons events, JVM memory limits |
| M13 Large benchmark | done | M13 commit | 10k hotels / 100k room types / 6M inventory / 1M bookings; auction 64 → 236 req/s (functional index), search 8 → 17.8 req/s (buffer pool + query), booking holds 528 req/s |
| M12 Advanced tests | done | M12 commit | 1,000 vs 10 rooms, multi-night, one night short, 120 mixed callbacks (JUnit); crash/restart/poison/2-instance script 23/23; gateway DNS bug fixed |
| M11 Owner decisions: daily budget + refund policy | done | M11 commit | per-day spend rows (ADR-0012), configurable demo refund policy + refunds audit table (ADR-0011); Booking 42, Renter 21 tests |

## M0 — what was done

* Read every Java/JS source, POM, package.json, config, schema and seed file.
* Built all three Maven projects, ran all tests, started all services against a disposable MySQL 8.4 container
  (results in AUDIT.md §5). Confirmed the shared-schema conflict and the broken partner-inventory mapping at runtime.
* Created AUDIT.md (52 verified findings: 11 P0), ROADMAP.md, ARCHITECTURE.md, BENCHMARK.md (method only), CLAUDE.md, ADR-0001, ADR-0002.

## M1 — what was done

* Root `pom.xml` (parent + aggregator, JaCoCo), module `platform-common` (ADR-0002).
* Packages `com.example.demo` → `com.hotelbooking.{auth,booking,renter}`; main classes `AuthApplication`, `BookingApplication`, `RenterApplication`.
* Removed dead code listed in AUDIT ARC-05 (Order/Inventory sample, duplicate `@SpringBootApplication`, unused mail service,
  unused ranking copy in Renter, misplaced `schema-review.sql`, `test.csv` files, empty `docker` file, schema fragments).
* Removed the two DB-dependent `contextLoads` tests (they never passed without a DB); they are replaced by Testcontainers tests in M2–M4.
* jjwt kept temporarily so the tree builds; removed in M2/M3.
* Build: `mvn -B install -DskipTests` → SUCCESS for all 4 modules.

## M2 — what was done

* Auth rewritten on its own schema `auth_db` (Flyway `V1__auth_schema.sql`, `ddl-auto=validate`); old `schema.sql` and the
  e-mail-by-HTTP client removed. Every e-mail (verify, reset, login OTP) is a `notification.requested` outbox event
  written in the same transaction; the relay redacts the payload (OTP, links) after publishing.
* Tokens: RS256, key from PEM env vars (ephemeral key only in `dev`/`test`; `prod` refuses to start otherwise),
  JWKS at `/.well-known/jwks.json`, claims `iss/aud/sub/roles/email/tv/jti/typ`. `tv` (token version) lets logout-all,
  password change and reset revoke access tokens inside Auth at once; other services rely on the 15 min TTL.
* Client-credentials grant `POST /api/auth/oauth2/token` (HTTP Basic) for Booking/Renter → Notification calls; audience `hotel-booking-internal`.
* Login orchestration is not one transaction: each security counter (password failures, OTP failures, lock, cooldown)
  commits on its own and the error is thrown afterwards, so failed attempts are never rolled back (SEC-06/SEC-09).
  OTP is issued only after a correct password, stored as HMAC, bound to a challenge id and the user, 5 tries then 10 min cooldown.
* Refresh tokens: hashed, rotated under `SELECT … FOR UPDATE`, families revoked on reuse. Logout requires an access token
  and only revokes the caller's own family (SEC-03); `allSessions=true` revokes everything.
* Redis rate limits (login per IP/e-mail, OTP verify per challenge, OTP issue per user, register per IP, reset per e-mail)
  with an in-memory fallback if Redis is down. Client IP comes from Tomcat's RemoteIpValve (`forward-headers-strategy: native`),
  which trusts `X-Forwarded-For` only from internal proxy addresses.
* Dev seed only with profile `dev` (+ `auth.dev-seed.enabled`): fixed ids 1–7, INSERT IGNORE, never resets existing accounts.
* Google sign-in kept as a feature (it was configured but never wired): profile `google`; redirect carries a one-time
  60 s code (stored hashed in Redis) that the frontend exchanges via `POST /api/auth/oauth2/exchange`, so no token appears in a URL.
* Tests (real MySQL 8.4 / Redis 7 / RabbitMQ 3.13 via Testcontainers, over HTTP): `mvn -B -pl Auth_Service -am verify`
  → 23 tests, 0 failures. Covers register/verify, duplicate/weak password, password lockout persistence,
  OTP brute force + cooldown, OTP replay and cross-user use, per-e-mail rate limit, refresh rotation/reuse, 10-thread
  concurrent refresh (exactly one wins), logout isolation, logout-all, password change and reset revocation, token claims/JWKS,
  tampered tokens, client-credentials grant, dev seed absent outside `dev` and idempotent inside it, and that tokens/OTP/challenge/passwords never reach the logs.
* Not tested: Google login against real Google (needs real credentials).
* Jackson 3 note: `FAIL_ON_NULL_FOR_PRIMITIVES` is on by default, so request DTOs must use boxed types for optional fields.

## M3 — what was done

* `booking_db` (Flyway V1): catalogue with partner external codes and owner ids, `room_inventory(total, reserved,
  status, restrictions)` with CHECK, bookings with price snapshot + hold deadline + per-user idempotency key,
  `payments`, `payment_callbacks`, reviews, atomic `hotel_rating_summary`, `reviewer_profiles` read model, outbox/inbox.
* Identity comes from the JWT (`sub`, `email`) verified with Auth's JWKS; Booking no longer reads Auth's `users` table.
* Reservation/release, state machine, lock order and jobs: ADR-0003. Payments: ADR-0004.
* Partner inventory sync (`POST /api/v1/partners/inventory/sync`, same JSON as before) now lives in Booking, owner/admin
  only, atomic per request, idempotent by `request_id`, refuses totals below reserved rooms (409 + ops alert).
  Restrictions (stop-sell, min/max stay, closed to arrival/departure) are stored and enforced by booking and search.
* Events in the outbox: `booking.created|confirmed|cancelled|expired|payment_failed|completed`, `payment.refund_required`,
  `catalog.hotel.upserted`, plus `notification.requested` (customer e-mails) and ops alerts (PAYMENT_FAILED, INVENTORY_ABNORMAL).
  Consumer: `auth.user.registered` → reviewer profiles (processed_events idempotency, DLQ for poison messages).
* Search: one aggregate SQL statement instead of 1 + H + 3R queries; same ranking formulas; optional paging.
* Found by the tests and fixed: loading a Payment before taking the row lock left a stale entity in the persistence
  context, so concurrent duplicate callbacks would have flipped a SUCCEEDED payment to REFUND_PENDING.
* Tests: `mvn -B -pl Booking_Service test` → 31 tests, 0 failures (Testcontainers MySQL/Redis/RabbitMQ, real HTTP):
  happy path VNPay, MoMo failure release, forged/tampered/unsigned callbacks, wrong amount, unknown order, expiry + late
  payment refund, cancel pending/confirmed/other user's, completion, invalid input (negative rooms, past dates, foreign
  room type, wrong audience), partial availability, idempotency (replay, different body, other user), concurrency
  scenarios A (30 clients / 5 rooms → exactly 5), B (20 duplicate callbacks → 1 confirmation), C (15 cancels → 1 release),
  C2 cancel vs payment, D expiry vs payment, E (10 retries with one key → 1 booking), partner sync auth/idempotency/oversell,
  stop-sell and min-stay in booking and search, search ranking/paging, 20 concurrent reviews keep the aggregate exact,
  verified stay + duplicate-text penalty, `auth.user.registered` consumer idempotency, poison message → DLQ,
  VNPay/MoMo HMAC against vectors computed independently in Python, prod guard, pricing rules, dev profile boot + seed.
* Not tested: real VNPay/MoMo endpoints (no merchant credentials).

## M16 — what was done

* Regression on a fresh stack (`down -v`, all images rebuilt, observability profile, `TRACING_EXPORT_ENABLED=true`):
  * smoke 18/18
  * failure injection 16/16
  * resilience 23/23
  * observability 13/13 (12 at first; M16 CI showed metrics that only exist after traffic, so the check now drives one booking + payment first)
* Test suites: `mvn -B clean verify` 102 tests green (on the M15 code; M16 changed no Java). `npm test` 37, lint 0
  problems, `npm audit --omit=dev` 0.
* Coverage, line / branch:

  | Module | Line | Branch |
  |---|---|---|
  | Auth | 80.3 % | 58.7 % |
  | Booking | 85.1 % | 63.7 % |
  | Renter | 89.4 % | 70.4 % |
  | Gateway | 96.5 % | 62.5 % |
  | platform-common (own tests) | 21.9 % | 16.7 % |
  | Notification | 93.2 % | 78.5 % |

* `observability-check.sh` failed once right after the resilience run: the renter target was still "down" until its
  next scrape. The check now waits up to 90 s for all targets.
* ADR-0015 corrected: the functional `LOWER(location)` index serves Renter's auction, not search. Search still filters
  with `LIKE '%city%'`.
* Documentation updated for the final state: FINAL_REPORT.md, README.md, ARCHITECTURE.md (refunds, daily budget,
  circuit breakers, outbox isolation, tracing gap) and INTERVIEW_GUIDE.md (bugs found by running, daily budget,
  refunds, next steps). `docs/PR_DESCRIPTION.md` holds the PR text. No PR has been opened.
* The acceptance criteria that can be met here are met or documented. The remaining items are BLOCKED or MISSING for
  stated reasons (ACCEPTANCE_MATRIX §4). Per the owner's instruction, no further refactoring was done.

## M15 — what was done

* **ACCEPTANCE_MATRIX.md**: every master-task requirement (phases 0–11, 25 criteria) and every owner request of
  2026-12-19, with source, evidence and one of VERIFIED / IMPLEMENTED_NOT_VERIFIED / PARTIAL / BLOCKED / MISSING.
  VERIFIED only with an automated test, an automated stack script or a recorded benchmark.
* **FEATURE_PARITY.md**: every original endpoint and business behaviour (original commit `48a0876`) compared with the
  current code; removed code and where the behaviour lives now. Corrected one claim while writing it: ranking scores are
  absolute, so per-candidate scoring was already correct (AUDIT BUS-15), and the parity doc says so.
* **Bug found by CI (ARC-20, P1)**: the M14 CI run failed in failure injection F1 (503 on the mock payment while RabbitMQ
  was down). Root cause: the outbox relay held its claiming transaction open while `send()` waited for the unreachable
  broker, and at REPEATABLE READ its locking read held a gap lock that every new outbox row falls into, so payment and
  booking transactions waited on it. It was reproduced on the stack (`Lock wait timeout` on an outbox INSERT, relay
  transaction open for more than 20 s). Earlier runs had passed by timing. Fix:
  * the relay transaction now runs at READ COMMITTED;
  * a batch stops at the first broker failure;
  * the AMQP connection timeout is set to 5 s.
  `OutboxRelayLockingTest` (real MySQL) fails on the old code with the same lock timeout. With the fix, the same INSERT
  takes 0.13 s on the stack while the broker is down.
* **Missing pieces completed**:
  * ERDs for the three databases, plus sequence diagrams for auth/refresh, expiration, outbox and cancellation/refund
    (`docs/diagrams.md` §8–12). The stale click diagram and the data ownership table were corrected.
  * `docs/runbooks/backup-restore.md`. The procedure was exercised: dump of the 3 schemas, `booking_db` restored into a
    scratch schema, row counts matched.
  * `docs/runbooks/legacy-data-migration.md`, a plan only. There is no automated migration from the original shared
    schema (it had conflicting definitions and only demo data), so the matrix marks this MISSING.
  * ADR-0014 (Redis usage, no read cache), ADR-0015 (search and ranking), ADR-0016 (testing strategy).
  * OpenAPI contract tests in Auth, Booking and Renter.
  * `scripts/observability-check.sh`: Prometheus targets and rules, key metrics, the Grafana dashboard, and a
    gateway → booking trace in Jaeger (12/12). It was added to the CI stack job.
  * A stale `docs/events.md` reference was fixed, and the envelope field list in the docs now matches `EventEnvelope`.
* Tests: platform-common 3 (new `OutboxRelayLockingTest` ×2), Auth +1, Booking +1, Renter +1 (OpenAPI).

## M14 — what was done

* **Resilience4j** (ADR-0013): one breaker per upstream on every gateway route, JSON 503 fallback, metrics + alert.
  `GatewayCircuitBreakerTest` (dead upstream → open → short-circuit → recovery). Verified live with Renter stopped.
* **Notification metrics**: `prom-client`, `GET /metrics` (default process metrics, `notification_messages_total{outcome}`,
  processing histogram); Prometheus job `notification`; alerts `CircuitBreakerOpen`, `NotificationRetriesHigh`
  (promtool: 8 rules OK). Node tests 37.
* **Static checks in CI** (new `static-checks` job): gitleaks over the full history (6 findings, all reviewed false
  positives in my own commits: test fixtures and dev/test-profile placeholder keys, listed in `.gitleaksignore`; no real
  credential found, nothing to rotate), shellcheck on all scripts, promtool. ESLint (recommended rules) in the
  notification job: 0 problems.
* **Verified working on the live stack**: Prometheus scrapes all 7 targets (auth, booking, renter, gateway,
  notification, rabbitmq ×2) and has outbox, breaker and notification series; Jaeger receives traces from api-gateway,
  auth, booking and renter (13 multi-service traces after one smoke run, with `TRACING_EXPORT_ENABLED=true`); Grafana
  healthy; smoke 18/18.
* **Review fixes**: ARC-17 outbox gave up on events after ~1 h of broker outage (now never; regression test fails on the
  old code); ARC-18 no container memory limits with `MaxRAMPercentage=75`. Documented ARC-19 (async hop not traced).
* `bench/cleanup-*.sql` removes the benchmark rows (the bench ads otherwise win every Hanoi auction and the smoke
  test's ad check fails).

## M13 — what was done

* Datasets 1k and 10k (10,004 hotels, 100,007 room types, 6.0M inventory rows, 1.0M bookings, 20,004 campaigns) seeded in
  ~1.5 min; new k6 scripts for uncontended booking holds and the auction; `bench/run-k6.sh` samples CPU/RAM; raw outputs
  and SQL plans in `bench/results/`. BENCHMARK.md §3.
* Booking holds scale (558 → 528 req/s); search (129 → 8 req/s) and auction (367 → 64 req/s) did not.
* Fixes, each measured before/after on the same data: MySQL buffer pool configurable, default 1G (search 8 → 14.6 req/s);
  Renter `V3__hotel_location_index.sql` functional index on `LOWER(location)` (auction 66 → 236 req/s, p95 401 → 124 ms);
  search folds arrival/departure restrictions into the inventory range read (14.6 → 17.8 req/s). The restriction test
  was extended first and passes on the old and the new query.
* Remaining limit documented: search is O(size of the city); counters/caching not added without a requirement.
* Tests: Booking 46, Renter 21, 0 failures.

## M12 — what was done

Owner's final-acceptance list (2026-12-19), scenarios not covered before:
* `AdvancedConcurrencyTest` (Booking, real HTTP + MySQL): 1,000 concurrent requests for 10 rooms → exactly 10 × 200,
  990 × 409, no 5xx, reserved = 10 on both nights (≈5 s); 60 overlapping 3-room / 4-night requests → every night equals
  the sum of the bookings covering it and stays ≤ total; a range with one short night or a missing inventory row
  reserves nothing, 20 racers over the short night → 1 winner; 100 success + 20 failure callbacks racing → exactly one
  decides, the other outcome is DUPLICATE or a full refund, 120 callbacks audited.
* Already covered and re-run: concurrent refunds (M11), concurrent clicks / daily reset (M11), concurrent payout runs
  (`ReadModelAndPayoutTest`, 4 parallel runs), Notification retry → DLQ and poison → DLQ (jest + Testcontainers).
* `scripts/resilience-test.sh` (new, also in CI) against the compose stack: R1 MySQL restart (gateway 504 while down,
  no half-written booking, services recover without restart), R2 Booking SIGKILL with RabbitMQ down (outbox drains
  after restart, Renter receives the confirmation once, an overdue hold is expired by the restarted job and releases its
  room once), R3 Renter SIGKILL (queued events consumed after restart; an event re-published twice is ignored),
  R4 poison messages to the Renter and Notification DLQs while valid traffic continues, R5 two Renter instances
  (20 clicks spread over both: spend 9,000 = daily budget, ledger = spend, balance = total − spend; spentToday survives a
  restart of both). Result: 23/23. `failure-injection.sh` 16/16 and `smoke-test.sh` 18/18 on the same stack.
* **Bug found and fixed (AUDIT ARC-12):** the gateway kept a stale upstream IP for up to 10 min after a container
  restart (Reactor Netty DNS cache, Docker TTL 600 s). `UpstreamHttpClientConfig` caps it at 5 s.
* Flyway V2 migrations (Booking refunds, Renter daily spend) applied in place to the running stack's existing data.

## M11 — what was done

Owner answered the two open questions on 2026-12-19.
* **Daily budget (Renter, ADR-0012).** `V2__campaign_daily_budget.sql`: `campaigns.total_budget` and
  `campaign_daily_spend`. `Wallets.charge` locks the wallet row, then reserves the day's spend conditionally, debits the
  wallet and writes the ledger row. The auction filters/caps by the remaining daily budget. Injected `Clock`.
  New tests: `DailyBudgetTest` (3). A deadlock (INSERT IGNORE + UPDATE on a fresh day row under concurrent clicks)
  was found by the tests and fixed by taking the wallet lock first. One test expectation was wrong (it assumed the
  auction stops serving impressions at a 1,000 balance; impressions are free, clicks are charged) and was corrected.
* **Refund policy (Booking, ADR-0011).** `RefundPolicy`/`RefundPolicyProperties` (`booking.refund-policy.*`), demo
  default ≥48h 100 %, 24–48h 50 %, <24h/after check-in 0 %, unfulfilled 100 %. `V2__refunds.sql` audit table (unique per
  payment, CHECK refund ≤ paid and refund + retained = paid). Cancel response now carries percent/amount/retained/rule;
  `GET /api/customer/bookings/{id}/refund`, `GET /api/admin/refunds` (routed by the gateway). `payment.refund_required`
  and the ops alert carry the refund amount, not the paid amount. Bug found by the tests and fixed: text-block SQL lost
  its trailing space (`refundsWHERE`).
  New tests: `RefundPolicyUnitTest` (5: exact boundaries, rounding, configurability), `RefundIntegrationTest` (6: tiers
  end to end, after check-in, 10 cancels + 40 callbacks racing → one refund, 100 late callbacks → one refund, cancelled
  booking never payout-eligible, admin queue and access).
* `mvn -B clean verify`: Auth 23, Booking 42, Renter 21, Gateway 5, 0 failures (2026-12-19).

## M10 — what was done

* Full regression on one commit: `mvn -B clean verify` (Auth 23, Booking 31, Renter 18, Gateway 5, 0 failures), Notification
  36 tests, `npm audit --omit=dev` 0, fresh compose stack healthy, smoke test 18/18, failure injection 16/16, refund alert
  observed end to end (cancel of a paid booking → `REFUND_REQUIRED` dry-run Telegram).
* AUDIT ARC-05/ARC-06 re-checked against the code and closed. No P0/P1 finding is open.
* `FINAL_REPORT.md`: acceptance criteria 1–25 with status and evidence, defects found by running things, and the list of
  what is missing for production (it is not production-ready).

## M9 — what was done

* `README.md` (new): architecture, service table, quick start, demo walkthrough (commands run against the compose stack
  and checked), test/benchmark results table, repository map.
* `docs/diagrams.md`: deployment, booking + payment sequence, booking state machine, event catalogue with producers and
  consumers, ads auction/click sequence, payouts, data ownership. Names copied from code, migrations and
  `definitions.json`.
* `ARCHITECTURE.md` §2 rewritten to describe the implemented system (it still described planned tables, Redis use by
  Booking/Renter and a partner sync in Renter).
* `docs/INTERVIEW_GUIDE.md`: pitch, original problems → fixes → proof, deep-dive answers with file references, trade-offs,
  next steps, limits.
* Gap found while writing the event catalogue (AUDIT ARC-11): `payment.refund_required` has no consumer, so a late or
  cancelled-after-payment refund reached nobody. Booking now writes a `REFUND_REQUIRED` ops alert in the same
  transaction; Notification gained the type, validation and a Telegram template. Tests: Booking 31/31 (late payment and
  cancel-after-payment assert the alert), Notification 36/36 (validator + template).
* `booking.created`, `booking.expired`, `booking.payment_failed` and `payment.refund_required` remain without a queue on
  purpose (future consumers); documented as unroutable in diagrams and the interview guide.

## M8 — what was done

* GitHub Actions: the M7 workflow ran on the backup-branch push and passed all three jobs (Java tests, Notification
  tests + audit, image build + full-stack smoke test). The compose job now also runs failure injection.
* `scripts/failure-injection.sh` (shared helpers in `scripts/lib/common.sh`, also used by the smoke test): stops one
  dependency at a time on the compose stack, books and pays through the gateway, restarts it and checks nothing was
  lost. Local run: 16/16 checks in ~60 s.
  * RabbitMQ down: booking and payment commit, 4 events wait in `booking_db.outbox_events`; after restart the outbox
    drains, Renter shows the owner notification, notification requests are delivered.
  * Notification down: payment unaffected, 2 requests wait in `notification.requests`, drained after restart.
  * Renter down: `booking.confirmed` waits in `renter.booking-events`, owner notification appears after restart.
  * Redis down: login works (Auth's in-memory fallback limiter), search works (gateway limiter fails open), booking
    and payment work; Notification's Redis client reconnected and delivered after Redis returned.
  * No message dead-lettered in any scenario.
* Concurrency: `Booking_Service` `ConcurrencyTest` already covers scenarios A–E (last-room race, duplicate callbacks,
  concurrent cancels, cancel vs payment, expiry vs payment, idempotent retries). Under k6 load: 200 attempts / 50 VUs
  on a night with 10 free rooms → exactly 10 bookings, 190 × 409, `reserved_rooms = 10`.
* Benchmark (`bench/seed-dataset.sql`, `bench/k6/*.js`, results in BENCHMARK.md): search against 1k hotels / 10k room
  types / 600k inventory rows / 100k bookings was 1.6 req/s, p95 14 s at 20 VUs. Cause: inventory and booking
  aggregates computed over the whole catalogue on every request. Fixed with `LATERAL` aggregates per candidate
  (same results; Booking tests 31/31 pass): 82.5 req/s, p95 401 ms. AUDIT ARC-10.
* Coverage (JaCoCo from `mvn verify`, jest `npm run test:coverage`), line / branch: Auth 80.3 % / 58.7 %, Booking
  83.8 % / 59.1 %, Renter 89.2 % / 70.2 %, Gateway 95.4 % / 66.7 %, Notification 93.1 % / 77.7 %. `platform-common` has
  no tests of its own; it is exercised only through the services and not counted in a module report.
* Not done in M8: payment-callback and auction benchmarks, larger datasets, a single automated test that spans Java
  and Node in one JVM/jest run (covered instead by the compose smoke test and failure injection).

## M7 — what was done

* Dockerfiles: Java services and gateway package the verified jar (layered extraction, `eclipse-temurin:21-jre-alpine`,
  non-root); Notification is a two-stage Node 22 image with production dependencies only, running as `node`.
* `docker-compose.yml` rewritten: MySQL 8.4 with `infra/mysql/init` creating `auth_db`/`booking_db`/`renter_db` and a
  user per service with rights on its own schema only; Redis with password; RabbitMQ plus a one-shot `rabbitmq-init`
  that imports `infra/rabbitmq/definitions.json` (all consumer queues, DLQs, bindings, notification retry queue) before
  any service starts; auth, booking, renter, notification, gateway with readiness healthchecks; only the gateway port
  is published. Secrets only from `.env` (`.env.example` placeholders, `scripts/generate-dev-env.sh`).
* Observability profile: Prometheus (services, gateway management port, RabbitMQ aggregate and per-queue), six alert
  rules each linked to a runbook, Grafana with provisioned data sources and an overview dashboard, OTel collector →
  Jaeger. OTLP metric push disabled in all Java services (metrics are scraped); trace export behind
  `TRACING_EXPORT_ENABLED`.
* `.github/workflows/ci.yml`: `mvn -B verify`, Notification `npm test` + `npm audit --omit=dev --audit-level=high`,
  then image build + full-stack smoke test. **Not yet run on GitHub** (no workflow run from this environment); the same
  steps were run locally.
* Runbooks in `docs/runbooks/` (local stack, service down, outbox backlog, DLQ inspect/replay/purge, inventory
  mismatch, demo vs real deployment). ADR-0009.
* Bugs found by running the stack: Notification's RabbitMQ consumer was off by default (`RABBITMQ_ENABLED` defaulted
  to false), so notification requests piled up in the queue; the default is now true (tests disable it explicitly).
  Stale `target/classes` resources (an old `application.properties` in Booking) leaked into the jar; always
  `mvn clean package` before building images.
* Verification (local, Docker in the cloud container):
  * `mvn -B verify` → Auth 23, Booking 31, Renter 18, Gateway 5 tests, 0 failures. `npm test` → 35 tests, 0 failures.
  * `docker compose config` valid; fresh `docker compose down -v && up -d --wait` → all containers healthy.
  * `scripts/smoke-test.sh` → 18/18 checks through the gateway: JWKS, 401 without token, login, search, booking hold,
    mock VNPay confirm once + duplicate no-op, booking event reaching Renter's owner notification, campaign + wallet,
    public auction, click charged once with exactly one ledger row, no dead letters, notification queue drained
    (Notification logged dry-run e-mails for BOOKING_CONFIRMATION and PAYMENT_SUCCESS). Re-runnable.
  * Prometheus: all 5 targets up, 6 rules healthy, per-queue depth present; 15 rapid failed logins → 10× 401 then 5× 429
    at the gateway, visible in `spring_cloud_gateway_requests_seconds_count`. Jaeger shows traces spanning
    gateway → booking/renter. Grafana has both data sources and the dashboard.
  * DLQ replay procedure exercised: a poison message shovelled from `renter.booking-events.dlq` back to the queue was
    retried and dead-lettered again; the shovel removed itself.
* Known gaps: Notification exposes no Prometheus metrics; alerts are not routed (no Alertmanager); a non-JSON message
  is retried 5 times by the Java listeners before dead-lettering (harmless, could be made fatal immediately).

## M6 — what was done

* New module `Api_Gateway` (Spring Cloud 2025.1.1 / Gateway 5.0.1, WebFlux, port 8000; management port 8001). Route table,
  edge JWT rules, rate limits and header handling: ADR-0008.
* Tests: `mvn -B -pl Api_Gateway test` → 5 tests, 0 failures (stub downstream servers that echo what they receive,
  Redis via Testcontainers): routing per service and nothing else reachable (service actuators, Notification API,
  removed internal endpoint → 404); protected paths without/with malformed/expired/wrong-audience tokens → 401, forged
  token on a public path → 401, valid token forwarded unchanged, partner service token accepted; correlation id
  generated/kept/sanitised and returned; spoofed `X-Forwarded-For`/`X-Real-IP`/`Forwarded` replaced by the real peer;
  login limited to the configured burst then 429 while other groups keep their budget and IPNs are never limited; CORS
  allow-list (foreign origin → 403) and security headers.

## M5 — what was done

* Notification consumes `notification.requested` from RabbitMQ (`notification.requests`, same DLX convention as the
  Java consumers). Invalid/malformed → DLQ at once; transient failures → TTL retry queue (5 s, 10 s, 20 s, …) → DLQ after
  5 attempts. Sending is at-most-once per idempotency key via Redis `SET NX` (memory store only outside production).
* Internal HTTP API requires an Auth service token (RS256 against the JWKS, audience `hotel-booking-internal`, scope
  `notifications.send`); a small dependency-free verifier (signature, iss, aud, exp/nbf, scope, kid refresh throttle).
* `LOGIN_OTP` type and template added (Auth already emitted it). All templates escape HTML, only render http(s) links,
  and keep subjects on one line. Logs no longer contain payloads, bot tokens or full e-mail addresses; 5xx responses no
  longer echo internal messages; validation errors list field paths only.
* Dependencies: axios, uuid, joi, nodemon removed (built-in `fetch`, `crypto.randomUUID`); express 5, nodemailer 10,
  zod 4, jest 30. `npm audit --omit=dev` → 0 vulnerabilities (baseline: 10 incl. 1 critical). 18 moderate findings remain
  in dev-only transitive packages of jest/testcontainers (glob/minimatch) with no non-breaking fix.
* Removed the empty `event.publisher.js` placeholder. Health: `/health/live`, `/health/ready` (consumer + store).
* Tests: `npm test` → 9 suites, 35 tests, 0 failures: templates (XSS, javascript: links, header injection, OTP),
  validator against the exact payloads the Java services produce, JWT verifier (audience, issuer, expiry, scope, foreign
  key, alg none, kid refresh throttle), service idempotency and failure release, consumer outcome decisions, HTTP API
  (401/403/200/400, no payload echo, health), and Testcontainers RabbitMQ + Redis: 10 redeliveries across two consumer
  instances → 1 send, poison → DLQ, transient failures retried to success, permanent failure → DLQ after 3 attempts.
* Not tested: real SMTP/Telegram delivery (dry-run by rule); Java outbox → Node consumer end-to-end is covered in M8.

## M4 — what was done

* `renter_db` (Flyway V1). Renter no longer touches another service's tables: `hotels` (owner, location, rating) is
  built from `catalog.hotel.upserted` and the new `catalog.hotel.rating_updated` (emitted by Booking on every review);
  `booking_records` from `booking.confirmed|cancelled|completed` (forward-only status, so reordering is harmless).
* Owner notifications are created by the `booking.confirmed` consumer; the synchronous
  `/internal/renter/booking-notification` endpoint and Booking's HTTP client are gone. Owners list them per hotel and
  can mark them read.
* Security: JWKS resource server; auction and click public; campaigns, wallet, bid suggestions, notifications and
  payouts need OWNER/ADMIN plus a hotel-ownership check; statistics and payout operations are ADMIN-only; `/renter/verify`
  takes the user from the token.
* Wallet/auction/click: ADR-0005. Payout and KYC: ADR-0006. Redis, JPA and Lombok were dropped from Renter (plain JDBC,
  conditional SQL); the old inventory-sync code was deleted (it lives in Booking since M3).
* Tests: `mvn -B -pl Renter_Service test` → 18 tests, 0 failures (Testcontainers MySQL + RabbitMQ, real HTTP):
  ownership/role/anonymous checks on campaigns, floor/window validation, FUND ledger row; auction order from bid and
  server-side rating with a contradicting client trust score, money GSP prices within [floor, bid], last slot pays the
  floor, city/paused/expired filters, one ad per hotel, budget-capped bidding; 20 concurrent replays of one impression
  → exactly one charge; 30 concurrent clicks on a 10 500 VND wallet → exactly 10 charges, balance 500, ledger sum equals
  spend, never negative; expired/unknown tokens; city-scoped statistics with measured CTR and the original suggestion
  formula; catalog and booking events through the real broker incl. redelivery and poison message → DLQ; out-of-order
  rating/booking events; payout with the booking's commission snapshot, 7-day rule, refunded bookings excluded,
  4 concurrent batch runs → each booking in one line, rerun idempotent; manual transfer transitions and unique bank
  reference; KYC encrypted at rest, token user, rejected documents, bank outage → 503 + operator decision, logs only
  show `****9012`; GSP inverse-price unit test, validators, AES-GCM tamper detection, prod guard.
* Booking: `CatalogInventoryReviewTest` re-run after adding the rating event (8/8 pass); it asserts one
  `catalog.hotel.rating_updated` per review with the final rating. No other Booking code changed.
* Not tested: real bank-account lookup (no provider integrated; MANUAL in production by design).

## Decisions (business ambiguities resolved conservatively)

* A payment that cannot be honoured (booking expired/cancelled) is never auto-refunded: ops get a `REFUND_REQUIRED` alert and refund manually (no provider refund API in scope). The amount follows the refund policy (100 % for unfulfilled bookings, ADR-0011).
* (Owner, 2026-12-19) Refund policy is configurable; the shipped values are a DEMO policy: ≥48h before check-in 100 %, 24–<48h 50 %, <24h or after check-in 0 %, paid but booking expired/unavailable 100 %. Check-in time 14:00 hotel-local (assumption, configurable). Amounts round down. The retained part of a partial refund stays with the platform: no payout for cancelled bookings (no rule for sharing a cancellation fee with the hotel was given).
* No automated migration of data from the original shared schema: the original services created conflicting tables
  in one database (`CREATE TABLE IF NOT EXISTS`, first service to start wins) and it only held demo seed data. A plan
  is documented (`docs/runbooks/legacy-data-migration.md`); building and testing a migrator needs a real legacy DDL.
* (Owner, 2026-12-19) Campaign `dailyBudget` resets every business day in `renter.zone` (default Asia/Ho_Chi_Minh), no rollover. Optional `totalBudget` funds the wallet and caps the campaign; when omitted it equals the daily budget (old prepaid behaviour).

* Booking statuses: keep existing `PENDING_PAYMENT, CONFIRMED, CANCELLED, COMPLETED`; add `EXPIRED`, `PAYMENT_FAILED`.
  Legacy `PAID` rows are migrated to `CONFIRMED` (code already treated them as equivalent).
* A stay becomes `COMPLETED` automatically once its check-out date has passed while `CONFIRMED` (nothing set it before; payout depends on it).
* Payment failure/cancellation releases the rooms and ends the booking in `PAYMENT_FAILED` (master task 2.3).
* Payment that succeeds after the booking expired/was cancelled is recorded and flagged `REFUND_PENDING`; the booking is not revived.
* Commission: Booking's pricing rule (rate × base price before discounts, `pricing.commission-rate`) is kept as the single source; payout uses the snapshot stored on the booking.

* Ads quality comes from the hotel's weighted rating (Booking review aggregate); hotels without reviews get a neutral
  3.0 instead of the old minimum (0.1), otherwise a new hotel could almost never win. The client trust score is ignored.
* Minimum bid and minimum campaign budget equal the 1 000 VND floor (the old code allowed 0 and priced above the bid).
* A campaign whose balance is below its bid competes with its balance (it can never be charged more than it holds).
* Clicks are pay-per-click at the auction price; a click on an impression whose campaign ran out of money after the
  auction is logged but not charged. Impression tokens expire after 30 minutes.
* Payout eligibility keeps the original rule (COMPLETED, check-out ≥ 7 days ago). Cancelled-after-payment bookings are
  never paid out. Production payouts are recorded manually by an operator (no bank integration); dev/test simulate.
* KYC: the tax code is stored in clear (public registry); CCCD and bank account are encrypted. Without a bank provider
  the bank step is decided by an ADMIN in production. Resubmitting verification is still allowed (original behaviour).
* `/ads/campaigns/active` now returns only the caller's campaigns (ADMIN: all) instead of every advertiser's bids.

* Login lockout keeps both old behaviours: after 5 wrong passwords the account is locked for 15 min AND the next correct
  password requires an OTP (`OTP_REQUIRED`).
* Google sign-in links to an existing local account with the same e-mail only when Google reports `email_verified=true`.
* Directly exposed service ports are not trusted for `X-Forwarded-For` outside private ranges; in production only the gateway is published.

* A CONFIRMED booking can be cancelled until its check-out date, with the refund from the policy (M11; the M3 rule "only
  before check-in" relied on an assumed full refund). Finished stays cannot be cancelled (the old code allowed it).
* Booking limits (configurable): at most 30 nights, 10 rooms, 365 days ahead; check-in not in the past; rooms/guests >= 1.
  No guests-per-room rule was invented.
* `customerEmail` in the booking request is ignored; confirmations go to the account e-mail (prevents mailing arbitrary addresses).
* Inventory is per room type and date; partner `rate_plan_id` is accepted but not modelled (Booking has no rate plans).
* Partner `status` accepts OPEN/AVAILABLE and CLOSED/STOP_SELL. Restrictions are enforced (they were stored but unused before).
* "Verified stay" keeps the original rule (any CONFIRMED or COMPLETED booking at the hotel).
* Review spam text similarity now tokenises Unicode letters (the old regex dropped Vietnamese characters).
* Reviewer counters are now maintained: total_bookings on confirmation, verified_stays on completion, cancelled
  bookings on cancelling a confirmed booking (cancel rate = cancelled / total).
* Search results are paged (default 50, max 100) after ranking.

## Open questions for the owner

* None open. (Answered 2026-12-19: daily budget reset, refund policy.)

## Known blockers

* Payment provider sandbox credentials and contract (MoMo/VNPay): real integration, refund API, reconciliation.
* A Google OAuth client id/secret: Google login cannot be tested without one.
  Both are listed as BLOCKED in ACCEPTANCE_MATRIX.md.

## Next step

Roadmap M0–M16 complete. Remaining work needs outside input or is a deliberate follow-up (ACCEPTANCE_MATRIX §4,
FINAL_REPORT §6):

1. Payment provider sandbox credentials → real integration, refund API, reconciliation.
2. Google OAuth client → test Google login.
3. Trace propagation through RabbitMQ and an OTel SDK in Notification (ARC-19).
4. Key rotation (JWT, KYC), Alertmanager routing, a Maven dependency scanner.
