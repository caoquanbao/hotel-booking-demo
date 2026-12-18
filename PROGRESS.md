# PROGRESS

Last updated: 2026-12-18. Branch `refactor/production-grade` (backup push target `claude/project-thread-joovo2`, approved by owner).

## Milestone status

| Milestone | Status | Commit | Notes |
|-----------|--------|--------|-------|
| M0 Audit & baseline | done | M0 commit | AUDIT.md §5 holds the baseline |
| M1 Structure | done | M1 commit | parent POM, platform-common, package rename, dead code removed |
| M2 Auth: data + hardening | done | M2 commit | auth_db + Flyway, RS256/JWKS, OTP/lockout, refresh rotation, outbox e-mails, 23 tests |
| M3 Booking correctness | done | M3 commit | booking_db, inventory, payments, partner sync, search, reviews, 31 tests |
| M4 Renter / wallet / ads / payout | next | — | |
| M5 Messaging & Notification | not started | — | |
| M6 API Gateway | not started | — | |
| M7 Docker / CI / observability | not started | — | |
| M8 Tests & benchmark | not started | — | |
| M9 Docs | not started | — | |
| M10 Final review | not started | — | |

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

## Decisions (business ambiguities resolved conservatively)

* Booking statuses: keep existing `PENDING_PAYMENT, CONFIRMED, CANCELLED, COMPLETED`; add `EXPIRED`, `PAYMENT_FAILED`.
  Legacy `PAID` rows are migrated to `CONFIRMED` (code already treated them as equivalent).
* A stay becomes `COMPLETED` automatically once its check-out date has passed while `CONFIRMED` (nothing set it before; payout depends on it).
* Payment failure/cancellation releases the rooms and ends the booking in `PAYMENT_FAILED` (master task 2.3).
* Payment that succeeds after the booking expired/was cancelled is recorded and flagged `REFUND_PENDING`; the booking is not revived.
* Campaign `dailyBudget` is treated as the campaign's funded budget (current behaviour: never reset). Daily reset is not invented; listed as open question.
* Commission: Booking's pricing rule (rate × base price before discounts, `pricing.commission-rate`) is kept as the single source; payout uses the snapshot stored on the booking.

* Login lockout keeps both old behaviours: after 5 wrong passwords the account is locked for 15 min AND the next correct
  password requires an OTP (`OTP_REQUIRED`).
* Google sign-in links to an existing local account with the same e-mail only when Google reports `email_verified=true`.
* Directly exposed service ports are not trusted for `X-Forwarded-For` outside private ranges; in production only the gateway is published.

* A CONFIRMED booking can be cancelled only before the check-in date (the old code allowed cancelling stays already in
  progress or finished, which released past inventory). Cancelling a paid booking marks the payment REFUND_PENDING (full refund assumed).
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

* Should `dailyBudget` reset every day (true "daily" budget) or is it a one-off prepaid budget?
* Refund policy for cancelling a `CONFIRMED` booking (full refund assumed in the mock flow).

## Known blockers

* None yet. (Real MoMo/VNPay integration is out of scope without credentials and a contract.)

## Next step

M4 Renter: renter_db + Flyway, JWKS security with ownership checks, hotel read model from `catalog.hotel.upserted`,
owner notifications from `booking.confirmed`, wallet ledger, server-side auction/click pricing, payout from `booking.completed`.
