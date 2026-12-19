# ACCEPTANCE MATRIX

Each requirement of the master task (phases 0–11 and the 25 acceptance criteria) and of the owner's 2026-12-19 requests is
listed below with the code that implements it and the evidence that it works. Branch `refactor/production-grade`.
Compiled in M15 (2026-12-19). The test counts and CI result are confirmed by the M16 regression (FINAL_REPORT.md §1).

## How to read it

| Status | Meaning |
|---|---|
| **VERIFIED** | An automated test or an automated stack script checks it and passes. The evidence is named. |
| **IMPLEMENTED_NOT_VERIFIED** | The code or document exists and was reviewed, but nothing automated checks it. Documents always have this status. |
| **PARTIAL** | Part of the requirement holds. The gap is stated. |
| **BLOCKED** | Cannot be done or checked without something outside the repository (credentials, a provider contract). |
| **MISSING** | Not done. The reason is given. |

Evidence types:

- **T**: JUnit 5 or Jest test. It runs in `mvn -B verify` or `npm test`, and in CI. Java integration tests use Testcontainers with MySQL 8.4, Redis 7 and RabbitMQ 3.13.
- **S**: a stack script run against `docker compose`, also run in the CI job `compose-smoke`:
  - `smoke-test.sh` (18 checks)
  - `failure-injection.sh` (F1–F4, 16 checks)
  - `resilience-test.sh` (R1–R5, 23 checks)
  - `observability-check.sh` (O1–O4, 13 checks)
- **B**: a k6 run recorded in BENCHMARK.md, with raw output in `bench/results/`.

Modules:

- Auth = `Auth_Service`, test package `com.hotelbooking.auth`
- Booking = `Booking_Service`, test package `com.hotelbooking.booking`
- Renter = `Renter_Service`, test package `com.hotelbooking.renter`
- GW = `Api_Gateway`
- PC = `platform-common`
- Node = `Notification_Service`

## 1. The 25 acceptance criteria

| ID | Criterion | Implementation | Source | Test evidence | Status |
|---|---|---|---|---|---|
| AC-01 | No verified, unhandled P0 | All P0 findings in AUDIT.md are fixed, each with a regression test | AUDIT.md (SEC-*, BUS-*, FIN-* P0 rows) | T: `forgedOrTamperedCallbacksChangeNothing`, `mockGatewayIsDevAndTestOnlyAndProdGuardRefusesIt`, `otpFailuresArePersistedAndTriggerCooldown`, `devSeedIsNotActiveOutsideDevProfile`, `clickChargesTheAuctionPriceExactlyOnce`, `logoutRequiresAuthenticationAndCannotRevokeAnotherUsersSession`, `secretsAreNotLogged` | VERIFIED |
| AC-02 | No negative room quantity | `@Min(1) @Max` on `rooms`; DB `CHECK (reserved_rooms BETWEEN 0 AND total_rooms)` | `BookingDtos`, Booking `V1__booking_schema.sql` | T: `invalidRequestsAreRejectedWithoutTouchingInventory` | VERIFIED |
| AC-03 | No overselling under concurrency | One conditional UPDATE over all nights | `InventoryRepository`, `InventoryService` | T: `scenarioA_manyCustomersRaceForTheLastRooms`, `oneThousandRequestsCompeteForTenRooms` (1,000 requests, 10 rooms, exactly 10 bookings), `multiRoomMultiNightBookingsNeverOversellAnyNight`; B: k6 contention, 200 attempts for 10 rooms → 10 | VERIFIED |
| AC-04 | No partial reservation | `updated rows == nights`, otherwise rollback | `InventoryService.reserveAllNights` | T: `partialAvailabilityReservesNothing`, `rangeWithOneNightShortReservesNothing` | VERIFIED |
| AC-05 | Expired booking releases inventory exactly once | Conditional `PENDING_PAYMENT → EXPIRED` under a row lock, then release | `BookingCommandService.expire`, `BookingLifecycleJobs` | T: `expiredHoldReleasesRoomsAndLatePaymentNeedsRefund`, `scenarioD_expiryRacingWithPayment`; S: R2 (hold expired after a SIGKILL restart) | VERIFIED |
| AC-06 | Payment callback authenticated and idempotent | HMAC per provider, order/amount/currency checks, conditional state change, every callback audited | `PaymentCallbackService`, `VnPayGateway`, `MomoGateway`, `Signatures` | T: `forgedOrTamperedCallbacksChangeNothing`, `signedCallbackWithWrongAmountIsRejected`, `oneHundredDuplicateCallbacksConfirmOnceAndMixedResultsCannotUndoIt`, `scenarioB_duplicateSuccessCallbacksConfirmOnce`, signature tests against independent implementations; S: smoke "duplicate callback is a no-op" | VERIFIED |
| AC-07 | Notification failure never loses a paid booking | Outbox row in the same transaction; Notification is consumed asynchronously | `OutboxWriter`, `OutboxRelay` | S: F2 (Notification down), F1 (RabbitMQ down), R2; T: `aHangingPublishDoesNotBlockNewOutboxRows` (broker outage cannot block the payment transaction, ARC-20) | VERIFIED |
| AC-08 | Wallet never negative | `CHECK (balance >= 0)` + conditional UPDATE under a wallet row lock | `Wallets.charge`, Renter `V1` | T: `concurrentClicksNeverOverdrawTheWallet`, `dailyBudgetResetsAtLocalMidnightWithoutRolloverAndTotalBudgetCapsTheCampaign` | VERIFIED |
| AC-09 | No double deduction | Single-use impression (`clicked_at IS NULL`) + unique ledger reference `click:<impressionId>` | `ClickService`, `Wallets` | T: `clickChargesTheAuctionPriceExactlyOnce`; S: smoke "click charged once", R5 (2 instances) | VERIFIED |
| AC-10 | Ledger can be reconciled | One `wallet_ledger` row per balance change; balance = funding − Σ charges | `Wallets` | T: `concurrentClicksNeverOverdrawTheWallet` (ledger count/sum = balance); S: smoke "ledger has exactly one row", R5 "ledger reconciles" | VERIFIED |
| AC-11 | No duplicate payout | `payout_lines.booking_id` PK, DB job lock, `INSERT … WHERE NOT EXISTS` | `PayoutService` | T: `payoutUsesBookingSnapshotAndPaysEachBookingOnce` (4 concurrent runs), `cancelledBookingsNeverBecomePayoutEligible` | VERIFIED |
| AC-12 | Clear database ownership | 3 schemas, one owner each; read models via events | ADR-0001, `docs/diagrams.md` §7–8 | T: each service migrates and runs on its own schema only (all integration tests) | VERIFIED |
| AC-13 | No direct access to another service's DB | One MySQL user per service, granted only on its own schema | `infra/mysql/init/01-service-databases.sh`, compose env | S: every stack script runs with these users (a cross-schema query would fail with access denied); code review: no cross-schema SQL | VERIFIED |
| AC-14 | Flyway migrations work | Versioned migrations per service, `ddl-auto=validate` | `*/db/migration/V*.sql` | T: every integration test migrates an empty schema; S: compose fresh start; M11/M13 V2/V3 applied in place on a populated DB | VERIFIED |
| AC-15 | API gateway works | Spring Cloud Gateway 5: routes, edge JWT, Redis rate limits, CORS, headers, circuit breakers | `Api_Gateway` | T: `GatewayIntegrationTest` (5), `deadUpstreamOpensTheBreakerAndRecoveryClosesIt`; S: all scripts go through :8000 | VERIFIED |
| AC-16 | RabbitMQ retry and DLQ work | DLX per queue; Notification retry queue with TTL; reject without requeue for poison messages | `EventTopology`, `infra/rabbitmq/definitions.json`, Node consumer | T: `poisonMessageGoesToDeadLetterQueue`, Node `rabbitmq-redis.integration.test.js` (retry to success, permanent failure → DLQ, poison → DLQ); S: R4 | VERIFIED |
| AC-17 | Outbox and consumer idempotency tested | `processed_events` in the consumer transaction; Redis `SET NX` in Node | PC `ProcessedEventGuard`, consumers | T: `readModelsAreIdempotentAndOrderTolerant`, `userRegisteredEventBuildsReviewerProfileIdempotently`, `eventsPastMaxAttemptsStayPendingAndAreCountedAsStuck`, `aHangingPublishDoesNotBlockNewOutboxRows`, Node duplicate across two instances; S: R3 duplicate republished → ignored | VERIFIED |
| AC-18 | Authentication and authorization on every service | RS256/JWKS resource servers; service tokens for Notification; ownership checks | `SecurityConfig` per service, ADR-0010 | T: `protectedPathsNeedAValidTokenAndBadTokensAreRefusedEverywhere`, `ownerCreatesFundedCampaignAndOthersCannotTouchIt`, `customerSeesOnlyOwnBookings`, `ownerSyncsInventoryAndOthersCannot`, `statisticsAreCityScopedAndAdminOnly`, Node `jwt-verifier.test.js`, `http-api.test.js` | VERIFIED |
| AC-19 | Docker Compose starts the system | Healthchecks, startup order, only :8000 published | `docker-compose.yml` | S: CI `compose up --wait` then all scripts | VERIFIED |
| AC-20 | CI has a valid build and test configuration | 4 jobs: Java, Node, static checks, compose stack | `.github/workflows/ci.yml` | CI runs on the backup branch (result per commit in FINAL_REPORT §1) | VERIFIED |
| AC-21 | Metrics and tracing are observable | Actuator/Micrometer, prom-client, Prometheus, Grafana, OTel Collector, Jaeger | `infra/`, `observability-check.sh` | S: O1 7/7 targets up + 8 rules, O2 metrics collected, O3 dashboard provisioned, O4 gateway → booking trace in Jaeger. Gap: the asynchronous hop and Notification are not traced (ARC-19, see P9-TRACE-MQ) | PARTIAL |
| AC-22 | README and diagrams match the source code | Names copied from code and migrations; M15 refreshed §5, §7 and added §8–12 | README.md, `docs/diagrams.md` | Manual review only; no automated diagram check | IMPLEMENTED_NOT_VERIFIED |
| AC-23 | Tests and benchmarks have real results | Results come from actual runs; raw k6 output is committed | BENCHMARK.md, `bench/results/` | B: raw files; T/S: CI runs | VERIFIED |
| AC-24 | No existing business feature lost | Endpoint and behaviour comparison with the original code | FEATURE_PARITY.md | T: per-feature tests named there. Google login and the original mock-callback endpoint are not tested (needs credentials, removed for security) | PARTIAL |
| AC-25 | Production-readiness limits stated | Known limitations and gaps | FINAL_REPORT §5, `docs/runbooks/deployment.md` | document | IMPLEMENTED_NOT_VERIFIED |

## 2. Requirements by phase

### Phase 0 — audit, baseline, documentation

| ID | Requirement | Implementation / source | Evidence | Status |
|---|---|---|---|---|
| P0-AUDIT | Read the repository, verify the previous audit against the code | AUDIT.md (each finding has code evidence; disproved claims are marked, e.g. BUS-15) | document | IMPLEMENTED_NOT_VERIFIED |
| P0-BASE | Baseline build/test status, environment limits | AUDIT.md §5 (3 builds compile, context tests fail without MySQL, Booking 0 tests, Node 5) | recorded command output | IMPLEMENTED_NOT_VERIFIED |
| P0-DOCS | CLAUDE.md, ROADMAP.md, PROGRESS.md, AUDIT.md, ARCHITECTURE.md, BENCHMARK.md, `docs/adr/` | repository root, `docs/adr/0001–0016` | document | IMPLEMENTED_NOT_VERIFIED |

### Phase 1 — security

| ID | Requirement | Implementation / source | Evidence | Status |
|---|---|---|---|---|
| P1-PAY-MOCK | Mock payments only in dev/test, refused in prod | `@Profile({"dev","test"})` on `MockPaymentController`, `PaymentSafetyGuard` | T: `mockGatewayIsDevAndTestOnlyAndProdGuardRefusesIt` | VERIFIED |
| P1-PAY-SIG | Callback signature per provider, order/txn/amount/currency/ownership checks, replay | `PaymentCallbackService`, `Signatures` | T: `forgedOrTamperedCallbacksChangeNothing`, `signedCallbackWithWrongAmountIsRejected`, `unknownOrderIsReported`, `vnpaySignatureMatchesIndependentImplementation`, `momoSignatureMatchesIndependentImplementation` | VERIFIED |
| P1-PAY-REAL | Real provider integration | Not claimed. No credentials or contract | — | BLOCKED |
| P1-RENTER-SEC | Spring Security on Renter | Renter `SecurityConfig` (JWKS resource server) | T: Renter ownership tests | VERIFIED |
| P1-NOTIF-AUTH | Notification authentication | RS256 service-token verifier, audience `notification-service` | T: Node `jwt-verifier.test.js`, `http-api.test.js` | VERIFIED |
| P1-INTERNAL | Internal endpoints protected; service-to-service auth | `/internal/**` removed (events); client-credentials tokens (`POST /api/auth/oauth2/token`) | T: `clientCredentialsGrant`, GW `protectedPaths…` | VERIFIED |
| P1-JWT-ASYM | Asymmetric JWT instead of shared HS256 | RS256 + JWKS, `kid` | T: `accessTokenHasExpectedClaimsAndJwksIsPublished`, `tamperedOrForeignTokensAreRejected` | VERIFIED |
| P1-OWNERSHIP | No access to other users' bookings/campaigns/wallets/payouts/notifications | owner checks in services | T: `customerSeesOnlyOwnBookings`, `ownerCreatesFundedCampaignAndOthersCannotTouchIt`, `idempotencyKeyIsScopedPerUserAndBoundToTheRequest`, `verifiedPartnerIsStoredEncryptedForTheTokenUser` | VERIFIED |
| P1-JWT-CLAIMS | iss, aud, exp, jti, token_version | `TokenService`, `TokenVersionValidator` | T: `accessTokenHasExpectedClaimsAndJwksIsPublished`, `logoutAllSessionsRevokesAccessTokensImmediately` | VERIFIED |
| P1-REFRESH | Rotation, reuse detection, concurrency, revocation | `RefreshTokenService` | T: `refreshRotatesAndReuseRevokesTheFamily`, `concurrentRefreshWithTheSameTokenSucceedsOnce`, `passwordChangeRevokesExistingAccessAndRefreshTokens` | VERIFIED |
| P1-LOGOUT | Logout needs auth; cannot log out another account | `AuthController.logout` | T: `logoutRequiresAuthenticationAndCannotRevokeAnotherUsersSession` | VERIFIED |
| P1-OTP | Password before OTP; cooldown; persisted counters; no double count; challenge bound to user | `AuthService`, `OtpChallengeService`, `LoginAttemptService` | T: `otpFailuresArePersistedAndTriggerCooldown`, `passwordFailuresArePersistedAndLockTheAccount`, `correctOtpCompletesStepUpOnce`, `otpChallengeIsBoundToTheUser`, `otpCodesAreSixDigitsAndHashesAreKeyedPerUser` | VERIFIED |
| P1-RATE-REDIS | Distributed rate limits in Redis; behaviour when Redis is down | Auth `RateLimiter` (in-memory fallback), GW Redis limiter (fail-open) | T: `loginIsRateLimitedPerEmail`, `sensitiveAuthEndpointsAreRateLimitedPerClient`; S: F4 | VERIFIED |
| P1-LOGS | No tokens, Authorization headers, OTPs, passwords or reset tokens in logs | redacted logging, no body logging | T: `secretsAreNotLogged`, `bankOutageKeepsTheRequestForReviewAndNeverLogsTheNumber` | VERIFIED |
| P1-SEED | Dev seed only in dev/test; does not reset passwords | `DevSeedRunner` `@Profile("dev")` | T: `devSeedIsNotActiveOutsideDevProfile`, `devSeedIsRestrictedToDevProfile`, `seedsDemoAccountsOnceWithoutResettingThem`, `prodRefusesEphemeralKeysAndDevSeed` | VERIFIED |
| P1-SECRETS | No secrets in the repo, `.env.example` placeholders, env-based config | `.env.example`, `scripts/generate-dev-env.sh` | CI: gitleaks over full history (6 reviewed false positives in `.gitleaksignore`) | VERIFIED |
| P1-DEPS | Dependency vulnerabilities | `npm audit --omit=dev` in CI (0 runtime vulns). No Maven vulnerability scanner (OWASP dependency-check needs an NVD API key) | CI Node job | PARTIAL |
| P1-HEADERS | Security headers and CORS | GW `EdgeFilters`, CSP/XFO/nosniff | T: `corsAndSecurityHeaders` | VERIFIED |
| P1-VALID | DTO validation; dates; room type belongs to hotel; no default price; server-side ad price | `@Valid` DTOs, `BookingCommandService`, `AuctionService` | T: `invalidRequestsAreRejectedWithoutTouchingInventory`, `priceIsClampedBetweenFloorAndOwnBid`, `auctionRanksByBidAndServerSideRatingAndPricesInMoney` | VERIFIED |

### Phase 2 — booking, inventory, payment correctness

| ID | Requirement | Implementation / source | Evidence | Status |
|---|---|---|---|---|
| P2-STATE | Explicit booking state machine; no arbitrary updates | `BookingStatus`, conditional transitions in `BookingRepository`; ADR-0003; diagram §3 | T: `cancelPendingAndConfirmedBookings`, `cancellingAfterCheckInRefundsNothingAndEndedStaysCannotBeCancelled`, scenarios C/C2/D | VERIFIED |
| P2-INV-ATOMIC | Atomic multi-night reservation, unique (room_type, date), no overselling | conditional UPDATE, `uk_room_inventory_room_date`, CHECK | T: AC-03/AC-04 tests | VERIFIED |
| P2-INV-OWNER | One authoritative inventory source | Booking owns inventory; partner sync moved from Renter (ADR-0003) | T: `ownerSyncsInventoryAndOthersCannot`, `syncIsIdempotentAndCannotGoBelowReservedRooms` | VERIFIED |
| P2-DEADLOCK | Deadlock handling and bounded retry | Fixed lock order (booking row, then payment, then inventory). A lock timeout maps to 503 `TEMPORARILY_UNAVAILABLE`, and the client retries with the same idempotency key. No server-side automatic retry | `PaymentCallbackService`, `CommonExceptionHandler` | T: concurrency scenarios show no deadlock errors under load; the retry path is not tested | PARTIAL |
| P2-EXPIRY | Configurable hold (15 min), scheduler, release once, multiple instances, restart, late callback | `booking.hold-ttl` (15m), `BookingLifecycleJobs` (every instance, row lock + conditional transition) | T: `expiredHoldReleasesRoomsAndLatePaymentNeedsRefund`, `scenarioD_expiryRacingWithPayment`, `latePaymentIsRefundedInFullOnceEvenWithOneHundredCallbacks`; S: R2 | VERIFIED |
| P2-PAY-STATE | Payment state separate from booking state; success recorded once; no duplicate commission/payout | `PaymentStatus`, unique `booking_id` and `order_id` | T: `bookAndPayWithVnpayConfirmsOnceAndEmitsEvents`, scenario B, `oneHundredDuplicateCallbacks…` | VERIFIED |
| P2-PAY-FAIL | Failure/cancel releases rooms | `PaymentCallbackService` → `PAYMENT_FAILED` | T: `momoFailureReleasesInventory` | VERIFIED |
| P2-PAY-HIST | Payment transaction history | `payments` + `payment_callbacks` (every callback, valid or not) | T: `forgedOrTamperedCallbacksChangeNothing` asserts audit rows | VERIFIED |
| P2-RECON | Payment reconciliation | Not implemented: needs provider settlement reports. Internal consistency (paid = booking amount) is enforced | — | BLOCKED |
| P2-REFUND | Refund flow / compensation | Configurable policy + `refunds` audit table; execution is a manual ops step (`REFUND_REQUIRED` alert) | T: `RefundIntegrationTest` (6), `RefundPolicyUnitTest` (5) | PARTIAL (no provider refund API: BLOCKED part) |
| P2-COMPLETE | Bookings become COMPLETED; payout only for eligible bookings | completion job; Renter eligibility COMPLETED + 7 days | T: `completedStaysAreMarkedForPayout`, `payoutUsesBookingSnapshotAndPaysEachBookingOnce`, `cancelledBookingsNeverBecomePayoutEligible` | VERIFIED |

### Phase 3 — data ownership and contracts

| ID | Requirement | Implementation / source | Evidence | Status |
|---|---|---|---|---|
| P3-DBPS | Database per service, least-privilege users, read models via events | ADR-0001, `infra/mysql/init` | AC-12/AC-13 | VERIFIED |
| P3-FLYWAY | Flyway, versioned, schema separated from demo seed, fresh-database start | migrations + `DevSeedRunner` (dev only) | T: all integration tests; `demoCatalogueIsSeeded` | VERIFIED |
| P3-MIG-LEGACY | Migration from the old schema tested with data | Plan only (`docs/runbooks/legacy-data-migration.md`). The original services created conflicting tables in one database with `IF NOT EXISTS`, so there is no single old schema, and it only ever held demo seed data | — | MISSING (plan documented) |
| P3-ERRORS | Standard error response and status codes | `ApiError` + `CommonExceptionHandler` (PC), GW fallback uses the same shape | T: status/code assertions across integration tests | VERIFIED |
| P3-OPENAPI | OpenAPI specification | springdoc per service (`/v3/api-docs`, disabled under `prod`); not routed through the gateway | T: `openApiDocumentDescribesThePublicContract` (Auth, Booking, Renter) | VERIFIED |
| P3-FRONTEND | Keep the existing frontend compatible | No frontend in the repository; API examples in README and scripts | — | IMPLEMENTED_NOT_VERIFIED (n/a) |
| P3-STRUCT | Dead code, duplicates, two `@SpringBootApplication`, package names, hard-coded localhost | M1 cleanup, `com.hotelbooking.*`, env config (AUDIT ARC-05/06) | build + grep re-check in M10 | IMPLEMENTED_NOT_VERIFIED |

### Phase 4 — distributed systems

| ID | Requirement | Implementation / source | Evidence | Status |
|---|---|---|---|---|
| P4-TX | No HTTP calls inside DB transactions; downstream failure never rolls back a payment | HTTP calls replaced by the outbox (ADR-0007) | S: F1–F3; T: `aHangingPublishDoesNotBlockNewOutboxRows` | VERIFIED |
| P4-OUTBOX | Outbox with confirms, retry, multiple instances, id/version/correlation/timestamp, retention | `OutboxWriter`, `OutboxRelay` (SKIP LOCKED, READ COMMITTED, confirms, capped backoff, 7-day cleanup) | T: `catalogAndBookingEventsArriveThroughRabbitMq`, `eventsPastMaxAttemptsStayPendingAndAreCountedAsStuck`, `aBatchStopsAtTheFirstBrokerFailure`; S: F1, R2 | VERIFIED |
| P4-ACK | Consumer acknowledgement at the right time | manual/auto ack after the DB transaction; reject on failure | T: `poisonMessageGoesToDeadLetterQueue`, Node `rabbitmq.consumer.test.js`; S: R3 (SIGKILL with queued events) | VERIFIED |
| P4-RETRY-DLQ | Bounded retry, backoff, DLQ, poison handling | Node: retry queue with TTL, max attempts → DLQ; Java: reject → DLQ | T: Node integration; S: R4 | VERIFIED |
| P4-DUP-ORDER | Duplicate events, ordering where needed | `processed_events`; read models tolerate out-of-order (newer status wins) | T: `readModelsAreIdempotentAndOrderTolerant`; S: R3 | VERIFIED |
| P4-BROKER-RESTART | RabbitMQ restart / network interruption | Spring AMQP reconnect; outbox keeps events | S: F1, R2 | VERIFIED |
| P4-VERSION | Event versioning | `eventVersion` in `EventEnvelope`; consumers ignore unknown fields; invalid payload → DLQ | T: `poisonMessageGoesToDeadLetterQueue` | VERIFIED |
| P4-CONTRACTS | Documented event contracts | `docs/diagrams.md` §4 | document | IMPLEMENTED_NOT_VERIFIED |
| P4-SAGA | Evaluate Saga; record the decision | Choreography, no orchestrator (ADR-0007) | document | IMPLEMENTED_NOT_VERIFIED |
| P4-TIMEOUTS | Connect/read timeouts | GW HTTP client connect 2 s / response 15 s; AMQP connection timeout 5 s; Notification provider timeouts | T: `deadUpstreamOpensTheBreakerAndRecoveryClosesIt` | VERIFIED |
| P4-CB | Circuit breaker where it fits; no infinite retry or retry storm | Resilience4j at the gateway (ADR-0013); outbox backoff capped; no blind HTTP retries | T: `deadUpstreamOpensTheBreakerAndRecoveryClosesIt`; manual: Renter stopped → 12×503 in 7–37 ms, `resilience4j_circuitbreaker_state` open=1 | VERIFIED |
| P4-BULKHEAD | Bulkhead if needed | Not added: no measured need (Hikari pools and virtual threads isolate per service) | ADR-0013 | IMPLEMENTED_NOT_VERIFIED (decided not needed) |

### Phase 5 — wallet, auction, commission, payout

| ID | Requirement | Implementation / source | Evidence | Status |
|---|---|---|---|---|
| P5-MONEY | BigDecimal/DECIMAL(19,2), rounding policy, currency, negative/overflow checks | DECIMAL everywhere; refunds round down; positive checks | T: `amountsAreSplitExactlyAndNeverExceedThePayment`, `pricingKeepsTheOriginalRules` | VERIFIED |
| P5-WALLET | DB ledger as source of truth; no Redis pre-deduction; idempotency key; audit; recovery | `campaign_wallets` + `wallet_ledger` (ADR-0005) | T: AC-08/09/10 tests; S: R5 (2 instances, restart) | VERIFIED |
| P5-DAILY | Daily budget per business day (owner decision) | `campaign_daily_spend`, wallet row locked first (ADR-0012) | T: `DailyBudgetTest` (3); S: R5 | VERIFIED |
| P5-AUCTION | GSP kept; server-side price; ownership/budget/status/bid checks; dedup; concurrency; no blocking async | `AuctionService`, `ClickService` | T: `gspPriceIsTheSmallestBidThatKeepsThePosition`, `auctionShowsOneAdPerHotelAndSkipsCampaignsThatCannotPayTheFloor`, `concurrentClicksNeverOverdrawTheWallet` | VERIFIED |
| P5-AUCTION-BENCH | Benchmark auction before/after | Functional index on `LOWER(location)` | B: 63.9 → 236.3 req/s at 10k hotels | VERIFIED |
| P5-FRAUD | Click fraud protection within scope | Single-use impressions with 30 min expiry; rate limits at the gateway. No behavioural fraud model | T: `clickChargesTheAuctionPriceExactlyOnce` | PARTIAL |
| P5-COMMISSION | One source, snapshot at booking, unaffected by later config changes | Booking `PricingService`, `commission_amount` on the booking, reused by payout | T: `pricingKeepsTheOriginalRules`, `payoutUsesBookingSnapshotAndPaysEachBookingOnce` | VERIFIED |
| P5-PAYOUT | Lifecycle, eligibility, no duplicates, concurrent batches, audit, recovery, no real transfers | `PayoutService` (PENDING/PROCESSING/PAID/FAILED, retry, admin mark-paid) | T: `payoutUsesBookingSnapshotAndPaysEachBookingOnce`, `operatorRecordsManualTransfersWithValidTransitions` | VERIFIED |
| P5-PAYOUT-RECON | Payout reconciliation | Lines carry the booking snapshot; totals equal the line sum. No bank statement reconciliation (no bank integration) | T: payout total asserted against lines | PARTIAL |

### Phase 6 — search, ranking, cache, performance

| ID | Requirement | Implementation / source | Evidence | Status |
|---|---|---|---|---|
| P6-N1 | Remove N+1 in search, pagination, filters | One aggregate statement (ADR-0015) | T: `searchIsPublicReportsAvailabilityAndRanksByRating`, `stopSellAndRestrictionsAreEnforcedBySearchAndBooking` | VERIFIED |
| P6-PLAN | EXPLAIN, indexes justified | `bench/results/*explain*`, Renter V3 functional index | B: plans committed | VERIFIED |
| P6-RANK | Ranking over the candidate set; weights; deterministic; trust/review kept | `OrganicRanking` unchanged formula (absolute normalisation, AUDIT BUS-15) | T: search ranking test | VERIFIED |
| P6-CACHE | Redis caching with keys/TTL/invalidation | Decided against a read cache (no measured hit potential; availability must be fresh); Redis used for rate limits, codes, idempotency (ADR-0014) | S: F4 (Redis down) | IMPLEMENTED_NOT_VERIFIED (decision) |
| P6-DATASET | Configurable generator: small/medium/large; target 10k hotels / 100k room types / 1M bookings | `bench/seed-dataset.sql`, `bench/seed-ads.sql` | B: 10,004 hotels, 100,007 room types, 6.0M inventory rows, 1,000,032 bookings, 20,004 campaigns | VERIFIED |
| P6-LOAD | k6: RPS, p50/p95/p99, errors, CPU, memory, before/after on the same machine | `bench/k6/*.js`, `bench/run-k6.sh` (docker stats sampling) | B: BENCHMARK.md §3 | VERIFIED |
| P6-LOAD-GAPS | DB query count per request, pool usage, cache hit rate | Query count measured for search (1 statement); pool usage visible in Grafana but not recorded in the benchmark; no cache | B (partial) | PARTIAL |

### Phase 7 — gateway and integration

| ID | Requirement | Implementation / source | Evidence | Status |
|---|---|---|---|---|
| P7-GW | Routing, auth, Redis rate limits, correlation id, CORS, errors, 1 MB request limit, timeouts, health | `Api_Gateway` | T: `GatewayIntegrationTest`; S: all scripts | VERIFIED |
| P7-SPOOF | Clients cannot forge identity / correlation headers | gateway overwrites `X-Forwarded-For`, strips identity headers | T: `correlationIdAndClientAddressAreSetByTheGatewayOnly` | VERIFIED |
| P7-FLOWS | Through the gateway: login, OTP, refresh, search, booking, mock payment, review, campaign, wallet, payout, notification | smoke test covers login, search, booking, mock payment, notification, campaign, auction, click, wallet | S: smoke 18/18. OTP, refresh, review and payout are tested at service level (T), not through the gateway | PARTIAL |
| P7-OAUTH | Google OAuth | optional `google` profile, one-time code exchange | needs a Google client id/secret | BLOCKED |
| P7-DEMO | API examples / scripts to demo the workflow | README demo section, `scripts/smoke-test.sh` | S: smoke | VERIFIED |

### Phase 8 — testing and quality

| ID | Requirement | Implementation / source | Evidence | Status |
|---|---|---|---|---|
| P8-UNIT | Unit tests of business rules | `UnitRulesTest` (Booking, Renter), `RefundPolicyUnitTest`, `UnitSafetyTest`, `OutboxRelayTest`, Node unit tests | T | VERIFIED |
| P8-IT | Testcontainers integration: migrations, queries, rollback, concurrency, messaging, cache, authn/z, contracts | all `*IntegrationTest`/`*Test` with containers | T | VERIFIED |
| P8-E2E | End-to-end scenario 1–14 | Steps 2–7 and 12–14 run in one flow (smoke). Steps 1 (register + OTP), 8 (completion), 9 (review), 10–11 (commission, payout) are covered by service integration tests, not in one cross-service run, because completion needs the check-out date to pass | S: smoke; T: `registerVerifyEmailThenLogin`, `completedStaysAreMarkedForPayout`, `reviewsUpdateTheWeightedRatingAtomically`, `payoutUsesBookingSnapshotAndPaysEachBookingOnce` | PARTIAL |
| P8-CONC-A | Scenario A: 1,000 requests, 10 rooms | | T: `oneThousandRequestsCompeteForTenRooms`, `scenarioA_…` | VERIFIED |
| P8-CONC-B | Scenario B: 100 duplicate callbacks | | T: `oneHundredDuplicateCallbacksConfirmOnceAndMixedResultsCannotUndoIt`, `scenarioB_…` | VERIFIED |
| P8-CONC-C | Scenario C: callback racing expiration/cancellation | | T: `scenarioD_expiryRacingWithPayment`, `scenarioC2_cancelRacingWithPaymentNeverLeaksInventory` | VERIFIED |
| P8-CONC-D | Scenario D: concurrent clicks | | T: `concurrentClicksNeverOverdrawTheWallet`, `clicksStraddlingMidnightAreChargedToTheirOwnDay` | VERIFIED |
| P8-CONC-E | Scenario E: concurrent payout workers | | T: `payoutUsesBookingSnapshotAndPaysEachBookingOnce` | VERIFIED |
| P8-FAIL | Failure injection: Notification/Renter/RabbitMQ/Redis down, DB failure, timeout, duplicates, restart, consumer crash, publisher crash, recovery | | S: F1–F4, R1–R5; T: `aHangingPublishDoesNotBlockNewOutboxRows` | VERIFIED |
| P8-OOO | Out-of-order messages | read models accept the newest state | T: `readModelsAreIdempotentAndOrderTolerant` | VERIFIED |
| P8-SEC | Security regression list (callback, signature, amount, negative rooms, logout, campaign/wallet access, internal endpoint, OTP abuse, JWT expiry, refresh reuse, cross-user, mock in prod, client ad price) | | T: tests named in P1 | VERIFIED |
| P8-COV | Coverage (JaCoCo, Jest) | JaCoCo report per module, `npm run test:coverage`; reports uploaded by CI | numbers in FINAL_REPORT §1 | VERIFIED |
| P8-STATIC | Lint, static analysis, secret scan | ESLint, shellcheck, promtool, gitleaks in CI. No Java static analyser (SpotBugs/Sonar) | CI | PARTIAL |

### Phase 9 — Docker, DevOps, observability

| ID | Requirement | Implementation / source | Evidence | Status |
|---|---|---|---|---|
| P9-DOCKER | Dockerfile per service, multi-stage, non-root, `.dockerignore`, healthcheck, graceful shutdown | `*/Dockerfile`, `server.shutdown: graceful`, Node SIGTERM handler | S: compose healthy; R2/R3 restarts | VERIFIED |
| P9-COMPOSE | Full stack, volumes, healthchecks, dependencies, network isolation, no DB exposure, resource limits, observability profile, safe reset | `docker-compose.yml` (only :8000 public; observability on 127.0.0.1; `mem_limit`) | S: CI stack | VERIFIED |
| P9-CI | Java/Node build, unit + integration, lint, static, dependency scan, images, coverage report, no deploy | `.github/workflows/ci.yml` | CI | VERIFIED (dependency scan Node only, see P1-DEPS) |
| P9-LOGS | Structured logs with correlation id, trace id, service, level; no sensitive data | logstash JSON encoder; MDC correlation/trace | T: `secretsAreNotLogged`; CI logs show JSON with `traceId` | VERIFIED |
| P9-METRICS | HTTP, latency, errors, JVM, Node, pool, RabbitMQ, Redis, business counters, outbox backlog, consumer failures, wallet, auction latency, payout; low cardinality | Micrometer counters (`booking.*`, `outbox.*`, `payment.*`), prom-client, RabbitMQ plugin. Redis exporter not included | S: O2 | PARTIAL (no Redis metrics) |
| P9-GRAFANA | Provisioned dashboard: overview, health, latency, errors, DB, messaging, business | `infra/grafana/dashboards/overview.json` (10 panels) | S: O3 | VERIFIED |
| P9-TRACE | OTel, Collector, Jaeger, propagation through the gateway and HTTP, sampling | Micrometer Tracing + OTLP → Collector → Jaeger | S: O4 | VERIFIED |
| P9-TRACE-MQ | Trace propagation through RabbitMQ; Node traced | Not implemented: the relay publishes from a scheduler thread; Node has no OTel SDK (ARC-19). `traceId` is stored in the envelope for manual correlation | — | MISSING |
| P9-ALERTS | Alerts and routing | 8 Prometheus rules with runbooks; no Alertmanager routing | S: O1 (rules loaded); CI promtool | PARTIAL |
| P9-OPS | Liveness/readiness, graceful shutdown, config validation, clear startup failure, backup/restore, migration docs, runbooks, troubleshooting | actuator probes, `/health/ready`, `PaymentSafetyGuard`, `prod` key checks; `docs/runbooks/*` incl. `backup-restore.md` | T: `prodRefusesEphemeralKeysAndDevSeed`, `prodRefusesSimulators`; backup/restore exercised once by hand (row counts matched) | VERIFIED (backup procedure: manual) |

### Phase 10 — documentation

| ID | Requirement | Implementation / source | Evidence | Status |
|---|---|---|---|---|
| P10-README | Professional English README | README.md | document | IMPLEMENTED_NOT_VERIFIED |
| P10-DIAGRAMS | Context, container, ownership, ERD per service, booking/payment/expiration/outbox/event flow/wallet/auction/payout/auth sequences, deployment | `docs/diagrams.md` §1–12, ARCHITECTURE.md | document. No separate C4 "system context" diagram; §1 deployment + ARCHITECTURE §2 cover it | IMPLEMENTED_NOT_VERIFIED |
| P10-ADR | ADRs for the 14 listed topics, each with context/problem/alternatives/decision/trade-offs/consequences | `docs/adr/0001–0016` (index maps every topic) | document | IMPLEMENTED_NOT_VERIFIED |
| P10-DEMO | Demo data without manual setup | `DevSeedRunner` (dev profile): accounts, hotels, 90 days of inventory | T: `demoCatalogueIsSeeded`, `seedsDemoAccountsOnceWithoutResettingThem` | VERIFIED |
| P10-INTERVIEW | INTERVIEW_GUIDE.md | `docs/INTERVIEW_GUIDE.md` | document | IMPLEMENTED_NOT_VERIFIED |

### Phase 11 — final review

| ID | Requirement | Implementation / source | Evidence | Status |
|---|---|---|---|---|
| P11-REVIEW | Security, correctness, architecture review | AUDIT.md (findings found by running things: ARC-12, 15, 17, 18, 20) | document + regression tests per fix | IMPLEMENTED_NOT_VERIFIED |
| P11-REGRESSION | Rerun build, all tests, stack scripts, migrations on a fresh DB, benchmark | M16 regression on a fresh stack (`down -v`) | T: 102 Java + 37 Node; S: smoke 18, failure 16, resilience 23, observability 13 (FINAL_REPORT §1); B: M13 benchmark not rerun in M16 (no performance-relevant change since) | VERIFIED |
| P11-REPORT | FINAL_REPORT.md with implemented/tested/verified/partial/blocked/not implemented | FINAL_REPORT.md | document | IMPLEMENTED_NOT_VERIFIED |

## 3. Owner requests of 2026-12-19

| ID | Requirement | Implementation / source | Evidence | Status |
|---|---|---|---|---|
| O-DAILY | Daily budget resets per day in a configurable zone (default Asia/Ho_Chi_Minh), no rollover, total budget enforced; races at midnight, multiple instances, restart | `campaign_daily_spend`, `renter.zone`, `MutableClock` tests, ADR-0012 | T: `dailyBudgetResetsAtLocalMidnightWithoutRolloverAndTotalBudgetCapsTheCampaign`, `clicksStraddlingMidnightAreChargedToTheirOwnDay`, `campaignWithoutTotalBudgetKeepsTheOriginalPrepaidRule`; S: R5 (two instances, restart keeps today's spend) | VERIFIED |
| O-REFUND | Configurable refund policy (demo default ≥48h 100 %, 24–48h 50 %, <24h/after check-in 0 %, unfulfilled 100 %); one place; idempotent; audited; never above paid; no wrong payout | `booking.refund-policy`, `RefundPolicy`, `refunds` table (UK payment, CHECKs), ADR-0011 | T: `demoTiersAtTheirExactBoundaries`, `policyIsConfigurable`, `amountsAreSplitExactlyAndNeverExceedThePayment`, `unfulfilledBookingsAreRefundedInFull`, `concurrentCancellationsAndDuplicateCallbacksRecordOneRefund`, `latePaymentIsRefundedInFullOnceEvenWithOneHundredCallbacks`, `cancelledBookingsNeverBecomePayoutEligible` | VERIFIED |
| O-MATRIX | ACCEPTANCE_MATRIX.md | this file | — | IMPLEMENTED_NOT_VERIFIED |
| O-PARITY | FEATURE_PARITY.md (endpoints + business behaviour + removed code) | FEATURE_PARITY.md | — | IMPLEMENTED_NOT_VERIFIED |
| O-ADV-1000 | 1,000 requests vs 10 rooms; multi-room multi-night; one night short | `AdvancedConcurrencyTest` | T: 3 tests named in P8-CONC-A, AC-03/04 | VERIFIED |
| O-ADV-CB | 100 duplicate callbacks; late callback | | T: `oneHundredDuplicateCallbacks…`, `latePaymentIsRefundedInFullOnceEvenWithOneHundredCallbacks` | VERIFIED |
| O-ADV-MONEY | Concurrent refund, campaign deduction, payout; daily reset | | T: `concurrentCancellationsAndDuplicateCallbacksRecordOneRefund`, `concurrentClicksNeverOverdrawTheWallet`, `payoutUsesBookingSnapshotAndPaysEachBookingOnce`, `DailyBudgetTest` | VERIFIED |
| O-ADV-RESTART | DB restart, application restart, outbox publisher crash, consumer crash recovery | | S: R1 (MySQL restart), R2 (Booking SIGKILL with RabbitMQ down), R3 (Renter SIGKILL with queued events) | VERIFIED |
| O-ADV-EVENTS | Duplicate and poison events, retry/DLQ | | S: R3 duplicate, R4 poison; T: Node retry/DLQ, `poisonMessageGoesToDeadLetterQueue` | VERIFIED |
| O-BENCH | 10k hotels / 100k room types / 1M bookings; RPS, p50/p95/p99, errors, CPU, RAM for search, booking and auction; SQL plans; same conditions before and after | `bench/` | B: BENCHMARK.md §3 (search 8.0 → 17.8 req/s, booking hold 527.5 req/s, auction 63.9 → 236.3 req/s, 0 errors, docker stats, EXPLAIN files) | VERIFIED |
| O-ARCH | Each architecture component actually working: SCG, DB-per-service, Flyway, Redis, RabbitMQ, Outbox, idempotency, retry/DLQ, Resilience4j, Prometheus, Grafana, OTel, tracing, Compose, GitHub Actions, Testcontainers, k6 | see rows AC-13–21, P4-*, P9-* | T/S/B as listed there; async tracing missing (P9-TRACE-MQ) | PARTIAL |
| O-REVIEW | Critical code review; fix verified bugs with regression tests | AUDIT ARC-12 … ARC-20 | T: `aHangingPublishDoesNotBlockNewOutboxRows`, `aBatchStopsAtTheFirstBrokerFailure`, `eventsPastMaxAttemptsStayPendingAndAreCountedAsStuck`, `deadUpstreamOpensTheBreakerAndRecoveryClosesIt`; S: R2 (gateway DNS) | VERIFIED |
| O-FINAL | Rerun everything, check CI, update reports, PR description (no PR) | M16 | FINAL_REPORT §1, `docs/PR_DESCRIPTION.md` | see FINAL_REPORT |

## 4. Not VERIFIED, at a glance

| Status | IDs |
|---|---|
| BLOCKED | P1-PAY-REAL, P2-RECON, P7-OAUTH (and the execution part of P2-REFUND): no provider credentials, contracts or Google client |
| MISSING | P3-MIG-LEGACY (plan only), P9-TRACE-MQ (async and Node tracing) |
| PARTIAL | AC-21, AC-24, P1-DEPS, P2-DEADLOCK, P2-REFUND, P5-FRAUD, P5-PAYOUT-RECON, P6-LOAD-GAPS, P7-FLOWS, P8-E2E, P8-STATIC, P9-METRICS, P9-ALERTS, O-ARCH |
| IMPLEMENTED_NOT_VERIFIED | documents (AC-22, AC-25, P0-*, P4-CONTRACTS, P4-SAGA, P10-*, P11-*), decisions not to build something (P4-BULKHEAD, P6-CACHE), P3-STRUCT, P3-FRONTEND (no frontend) |
