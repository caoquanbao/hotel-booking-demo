# PROGRESS

Last updated: 2026-12-18. Branch `refactor/production-grade` (backup push target `claude/project-thread-joovo2`, approved by owner).

## Milestone status

| Milestone | Status | Commit | Notes |
|-----------|--------|--------|-------|
| M0 Audit & baseline | done | M0 commit | AUDIT.md §5 holds the baseline |
| M1 Structure | done | M1 commit | parent POM, platform-common, package rename, dead code removed |
| M2 Auth: data + hardening | done | M2 commit | auth_db + Flyway, RS256/JWKS, OTP/lockout, refresh rotation, outbox e-mails, 23 tests |
| M3 Booking correctness | next | — | |
| M4 Renter / wallet / ads / payout | not started | — | |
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

## Open questions for the owner

* Should `dailyBudget` reset every day (true "daily" budget) or is it a one-off prepaid budget?
* Refund policy for cancelling a `CONFIRMED` booking (full refund assumed in the mock flow).

## Known blockers

* None yet. (Real MoMo/VNPay integration is out of scope without credentials and a contract.)

## Next step

M3 Booking: booking_db + Flyway (catalogue, room_inventory with CHECK, payments, payment_callbacks, outbox), JWKS resource
server, atomic all-nights reservation, payment state machine with signed callbacks, expiry/completion schedulers, tests.
