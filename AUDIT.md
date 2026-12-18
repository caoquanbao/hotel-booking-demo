# AUDIT — verified findings

Audit of the repository as it was at commit `48a0876` (branch `main`), performed 2026-12-18.
Every finding below was checked against the source code; "Evidence" points to the file/behaviour
that proves it. Items marked **(runtime-verified)** were also reproduced against a real MySQL 8.4.

Severity:
- **P0** — exploitable security hole or money/inventory corruption reachable by an anonymous or ordinary user.
- **P1** — serious correctness, security or reliability defect; needs a specific condition (race, outage) to hurt.
- **P2** — quality, hardening, maintainability.

Status column is updated as work proceeds (see `PROGRESS.md`): `open` / `fixed` / `fixed+tested` / `wontfix (reason)`.

## 1. Security

| ID | Sev | Finding | Evidence | Status |
|----|-----|---------|----------|--------|
| SEC-01 | P0 | Anyone can confirm any booking as paid. `/api/mock-payments/{gw}/{orderId}/callback?result=success` is `permitAll` and active in every profile. | `Booking_Service/.../controller/MockPaymentController.java`, `config/SecurityConfig.java` | fixed+tested (M3: simulator dev/test only, signed, prod guard) |
| SEC-02 | P0 | `/api/payments/callback` (public) performs no signature verification; `AbstractMockPaymentGateway.verifyCallback` trusts the `result` field and **defaults to SUCCESS when it is missing**. No amount, currency or booking check. `PaymentSignUtils` exists but is never called. | `payment/AbstractMockPaymentGateway.java#mapResult`, `service/PaymentService.java` | fixed+tested (M3: HMAC verification, amount check) |
| SEC-03 | P0 | `POST /api/auth/logout?email=` is unauthenticated (`/api/auth/**` is `permitAll`) and revokes the refresh tokens of the account named in the query string → anyone can log anyone out; 404 vs 200 enables user enumeration. | `Auth_Service/.../controller/AuthController.java#logout` | fixed+tested (M2) |
| SEC-04 | P0 | Renter Service has **no Spring Security at all**. Every endpoint is anonymous: create/pause campaigns for any hotel, charge clicks, run auctions, submit renter KYC (CCCD, tax code, bank account) for any `userId`, read owner notifications of any hotel, call the internal booking-notification endpoint, push partner inventory. | `Renter_Service/pom.xml` (no security starter), all controllers | fixed+tested (M4: JWKS resource server, owner/admin checks per endpoint, internal endpoint replaced by events) |
| SEC-05 | P0 | Notification Service `POST /api/notifications/send` is unauthenticated → open e-mail/Telegram relay (phishing from the company's sender address). | `Notification_Service/src/app.js`, `routes/notification.routes.js` | fixed+tested (M5: RS256 service token from Auth JWKS, audience hotel-booking-internal, scope notifications.send) |
| SEC-06 | P0 | Login OTP can be brute-forced without the password. `verify-otp` needs only e-mail + OTP; the failed-attempt counter is incremented inside a `@Transactional` method that then throws a `RuntimeException`, so the increment is **rolled back** and the 5-attempt cooldown never triggers. The IP/e-mail limiter is not applied to `verify-otp`. A 6-digit OTP (10⁶ space) is therefore guessable → account takeover of any `OTP_REQUIRED` account. | `AuthService#verifyOtp` (throws after `setFailedOtpAttempts`), Spring default rollback rules | fixed+tested (M2) |
| SEC-07 | P0 | `DevAuthSeedRunner` runs in **every** profile: on each start it resets `normal@test.com`, `unverified@test.com`, `otp@test.com` to password `123456` and logs raw OTP / reset / verification tokens. In production this is a backdoor. | `Auth_Service/.../dev/DevAuthSeedRunner.java` (plain `@Component`, no `@Profile`) | fixed+tested (M2) |
| SEC-08 | P0 | Client decides the ad click price: `POST /ads/click` takes `price` from the body and deducts it from the campaign wallet (anonymous, see SEC-04). | `Renter_Service/.../dto/RegisterClickRequest.java`, `AdsClickService` | fixed+tested (M4: price fixed by the server-side auction, single-use impression token) |
| SEC-09 | P1 | Password brute-force protection does not persist: `AuthService#login` increments `failedPasswordAttempts`, sets `OTP_REQUIRED`, calls `AccountLockService.onLoginFailure` and writes the audit event, then throws inside the same transaction → all rolled back. Only the in-memory, per-instance `LoginBruteForceService` works (lost on restart, not shared across instances). | `AuthService#login`, `AccountLockService`, `LoginBruteForceService` | fixed+tested (M2) |
| SEC-10 | P1 | OTP is generated **before** the password is checked (anyone who knows an `OTP_REQUIRED` e-mail can trigger OTPs) and is **never delivered** to the user (no notification call) → OTP-required users are locked out forever. | `AuthService#login` OTP branch, `LoginOtpService#ensureOtpSent` | fixed+tested (M2) |
| SEC-11 | P1 | Refresh rotation is not transactional and has no locking: two concurrent refreshes with the same token both succeed; reuse of a revoked token is rejected but does not revoke the token family (no reuse detection). | `AuthService#refresh` (no `@Transactional`) | fixed+tested (M2) |
| SEC-12 | P1 | Access tokens and `Authorization` headers are logged at INFO in Auth (`JwtProvider` logs the token) and in both JWT filters. | `Auth_Service/.../security/JwtProvider.java`, `JwtAuthenticationFilter` (Auth + Booking) | fixed+tested in Auth (M2); Booking and Renter have no token logging (M3/M4) |
| SEC-13 | P1 | One HS256 secret shared by every service; tokens have no `iss`, `aud`, `jti`; any service holding the secret can mint tokens for any user. `tokenVersion` / `passwordChangedAt` exist but are never checked. | `JwtProvider` (Auth, Booking), `application.properties` | fixed (M2–M4: RS256 + JWKS, iss/aud validated by every service) |
| SEC-14 | P1 | Booking authenticates requests by looking up the e-mail in Auth's `users` table (shared DB). | `Booking_Service/.../security/JwtAuthenticationFilter.java`, `entity/ReviewUser.java` | fixed+tested (M3: identity from JWT subject, no users table) |
| SEC-15 | P1 | Password policy (`PasswordValidator`) exists but is never applied (reset/change accept any password). No registration endpoint is exposed although `registerAndSendVerifyLink` exists. | `security/PasswordValidator.java`, `AccountSecurityService` | fixed+tested (M2) |
| SEC-16 | P1 | Renter KYC data (CCCD, bank account) stored in plaintext and the bank account number is written to error logs. | `RenterVerificationService#verifyBankWithRetry` | fixed+tested (M4: AES-256-GCM at rest, last 4 digits only, masked logs) |
| SEC-17 | P2 | 500 handlers return `ex.getMessage()` to clients (internal detail leak). | Auth `GlobalExceptionHandler`, Booking `ApiExceptionHandler`, Renter `GlobalExceptionHandler` | fixed (common handler in Auth, Booking, Renter) |
| SEC-18 | P2 | E-mail templates interpolate `recipient.name` / links into HTML without escaping. | `Notification_Service/src/templates/email/*.js` | fixed+tested (M5: escapeHtml on all values, http(s)-only links, single-line subjects) |
| SEC-19 | P2 | `customerEmail` in the booking request is free text → confirmation mails can be sent to any address. | `CreateBookingRequest` | fixed (M3: e-mails go to the account e-mail from the token) |
| SEC-20 | P2 | No security headers / CORS policy defined; OTP compare not constant-time. | all `SecurityConfig`, `LoginOtpService#verifyOtp` | OTP compare fixed (M2); CORS allow-list + security headers at the gateway (M6), services not published |
| SEC-21 | P1 | `npm audit --omit=dev`: 10 vulnerabilities (1 critical, 6 high, 3 moderate) in Notification Service dependencies. | baseline run, see §5 | fixed (M5: dependencies upgraded/removed; `npm audit --omit=dev` → 0; 18 moderate remain in dev-only jest/testcontainers transitive glob/minimatch) |
| SEC-22 | P2 | Google OAuth2 client is configured (and its env vars are mandatory at startup) but `oauth2Login()` is never enabled → feature is dead code. | Auth `SecurityConfig`, `CustomOAuth2UserService` | fixed (M2: optional `google` profile, one-time code exchange); not tested against real Google |

## 2. Booking, inventory, payment

| ID | Sev | Finding | Evidence | Status |
|----|-----|---------|----------|--------|
| BUS-01 | P0 | Negative room quantity inflates inventory. `rooms` is an unvalidated `int`; with `rooms=-5` the availability check (`min >= -5`) passes and `decreaseInventory` executes `available = available - (-5)` (guard `available >= -5` is true). Price uses `max(1, rooms)` so the attacker pays for one room. | `CreateBookingRequest`, `BookingService#createBooking`, `RoomInventoryRepository#decreaseInventory` | fixed+tested (M3) |
| BUS-02 | P0 | Partial / phantom reservation. `decreaseInventory` updates only the rows that satisfy `available >= rooms` and the code checks only `updatedRows == 0`. Missing inventory rows are invisible to `min()`. Between the separate check and update another booking can drain one night → some nights decremented, others not. A stay with no inventory rows for some nights is accepted. | `BookingService#createBooking`, `RoomInventoryRepository` | fixed+tested (M3) |
| BUS-03 | P0 | A downstream outage rolls back a valid payment. `onBookingConfirmed` is a synchronous `@EventListener` inside the callback transaction and `notifyRenter` (HTTP, no timeout, no try/catch) throws if Renter is down → the confirmation is rolled back, booking stays `PENDING_PAYMENT`, gateway receives 500. | `BookingService#onBookingConfirmed`, `RenterClient` | fixed+tested (M3: outbox events, no sync calls) |
| BUS-04 | P1 | `roomTypeId` is not checked against `hotelId`; when the room type does not exist the price silently defaults to 100 000. Dates are not validated on booking (check-out before check-in gives 1 night via `max(1, nights)`). | `BookingService#estimateBasePrice` | fixed+tested (M3: room type must belong to hotel, no default price, date validation) |
| BUS-05 | P1 | No payment expiry: `PENDING_PAYMENT` bookings hold inventory forever. | no scheduler exists | fixed+tested (M3: hold TTL + expiry job) |
| BUS-06 | P1 | Failed / cancelled payments do not release inventory. | `PaymentService#applyVerificationResult` | fixed+tested (M3) |
| BUS-07 | P1 | Concurrent cancels of the same booking both restore inventory (read-check-write without lock or conditional update). Cancelling a `CONFIRMED` booking issues no refund and no payout adjustment. | `BookingService#cancelBooking` | fixed+tested (M3) |
| BUS-08 | P1 | Duplicate payment callbacks race: status check then event publish without a lock or unique payment record → duplicate confirmations and side effects. No payment table / transaction history. | `PaymentService#markBookingPaid` | fixed+tested (M3) |
| BUS-09 | P1 | `Idempotency-Key` is globally unique, not scoped per user: another user replaying the key receives the first user's booking. Check-then-insert race produces a 500 on the unique index. | `BookingService#createBooking`, `uk_bookings_idem` | fixed+tested (M3) |
| BUS-10 | P1 | Nothing ever moves a booking to `COMPLETED`, so the payout batch (which only pays `COMPLETED`) never pays anything. | grep: no writer of `COMPLETED` | fixed+tested (M3: completion job) |
| BUS-11 | P1 | Commission computed twice with different rules: Booking stores 30 % of the **pre-discount base price** (`pricing.commission-rate`), Renter payout recomputes a hard-coded 30 % of **total_amount** (post-discount). Hotel payout differs from what the booking recorded. | `PricingService`, `PayoutService.COMMISSION_RATE` | fixed+tested (M3 snapshot on booking; M4 payout reuses it) |
| BUS-12 | P2 | Money handled as `long`/`double` in pricing then converted to `BigDecimal`; `BigDecimal.longValue()` truncation in responses; no currency field. | `pricing/*`, `CustomerBookingController#toLong` | fixed (M3: DECIMAL + currency column, exact conversions; VND has no minor unit) |
| BUS-13 | P1 | Two inventory models: Booking decrements `room_inventory`; Renter's partner sync writes `room_inventory_daily` whose `sold_inventory` is never updated by bookings. Partner sync therefore neither changes bookable stock nor protects sold rooms. | `Booking...RoomInventoryRepository`, `Renter...InventoryService` | fixed+tested (M3: single inventory in Booking, partner sync moved, ADR-0003) |
| BUS-14 | P1 | Partner inventory sync is broken at runtime: `HotelPartner` maps column `hotels.hotel_id` (does not exist), `HotelRoomType` maps table `hotel_room_types` (does not exist), `RoomInventoryDaily.hotelId` is `String` while the column is `BIGINT`. **(runtime-verified)** | entities vs `Renter_Service/.../db/schema.sql` | fixed+tested (M3: external codes on catalogue) |
| BUS-15 | P2 | Hotel search issues `1 + H + 3·R` queries (room types per hotel; min-availability, rating, booking count per room type), loads all hotels with no pagination. Ranking is called with a single candidate at a time; with the current absolute-normalisation formula this gives the same scores as batch ranking, so the issue is efficiency, not ordering (the earlier audit's claim of wrong ordering is **not** confirmed). | `CustomerSearchService#search` | fixed (M3: one aggregate query); benchmark in M8 |
| BUS-16 | P2 | Review counters and rating summary updated with read-modify-write without locking (lost updates under concurrency); `total_bookings`, `verified_stays`, `cancel_rate` used by trust score are never maintained. | `ReviewService`, `RatingAggregatorService` | fixed+tested (M3: atomic upserts/increments) |

## 3. Wallet, ads, commission, payout

| ID | Sev | Finding | Evidence | Status |
|----|-----|---------|----------|--------|
| FIN-01 | P1 | Wallet: Redis is deducted **before** the DB transaction; if the DB check fails (`nextBudget < 0`) or the transaction rolls back (e.g. click-log insert fails) Redis keeps the deduction → Redis and DB diverge, money "disappears". Redis outage makes every click fail. `INCRBYFLOAT` uses floating point. No ledger, no idempotency key, no reconciliation. `dailyBudget` never resets daily. | `WalletService#deductBudget`, `AdsClickService` | fixed+tested (M4: DB balance + CHECK, conditional decrement, unique ledger reference; Redis removed). dailyBudget reset: open question |
| FIN-02 | P1 | Auction pricing is not in currency units: `adRank = sigmoid(bid) × quality` ∈ (0,1), GSP price `= nextAdRank / quality + 0.01` ≈ < 1, so every winner pays the 1 000 floor regardless of bids; the floor can exceed the winner's own bid. Trust score is client supplied. | `AdsAuctionService#runAuctionInternal` | fixed+tested (M4: GSP threshold in VND, clamped to [floor, bid]; quality from rating read model) |
| FIN-03 | P1 | Auction runs `CompletableFuture.supplyAsync` on the common pool with a 50 ms `get` timeout; on timeout the task keeps running (DB + Redis calls), `parallelStream` nests more common-pool work → thread starvation under load. | `AdsAuctionService#runAuction` | fixed (M4: synchronous single query, no common-pool timeout) |
| FIN-04 | P1 | Campaigns: no ownership check, no hotel existence check, zero bid/budget allowed, no click de-duplication, budget check and deduction not atomic with respect to the auction. | `CampaignService`, `AdsClickService` | fixed+tested (M4: ownership, hotel existence, floor-based validation, click de-duplication) |
| FIN-05 | P1 | Payout: reads Booking's `bookings` table directly; whole monthly batch in one transaction; marks payouts `PAID` immediately ("simulate bank transfer"); multiple instances run the cron concurrently — PK on `payout_bookings.booking_id` prevents duplicates but a collision rolls back the whole batch. No reconciliation, no failure state. | `PayoutService`, `PayoutScheduler` | fixed+tested (M4: booking read model, per-hotel transactions, DbLock, PENDING/PROCESSING/PAID/FAILED, manual transfer in prod) |

## 4. Architecture, operations, code quality

| ID | Sev | Finding | Evidence | Status |
|----|-----|---------|----------|--------|
| ARC-01 | P1 | Single shared database `hotel_booking`; Auth, Booking and Renter each run their own, mutually inconsistent `schema.sql` with `CREATE TABLE IF NOT EXISTS` on start-up; whichever service starts first defines the shared tables. **(runtime-verified:** starting Renter first created `hotels(external_hotel_id …)`, which Booking's schema does not have). | three `schema.sql`, `spring.sql.init.mode=always` | fixed (M2–M4: auth_db, booking_db, renter_db, each with Flyway) |
| ARC-02 | P1 | Cross-service table access: Booking reads/writes Auth's `users`; Renter reads Booking's `bookings`; every seed script deletes every table. | `ReviewUser`, `BookingRecord`, `seed-mysql.sql` | fixed (M3/M4: no cross-database reads; read models from events) |
| ARC-03 | P1 | Synchronous HTTP inside DB transactions with no timeouts (`RestClient.create()`), e.g. `forgotPassword` fails/rolls back when Notification is down. | `AccountSecurityService`, all `NotificationClient` | fixed in Auth, Booking, Renter (outbox, no HTTP inside transactions) |
| ARC-04 | P1 | RabbitMQ: only partner inventory sync uses it; no DLQ, consumer exceptions are requeued forever (poison-message loop); no publisher confirms. Notification's RabbitMQ consumer and event publisher are empty stubs. | `RabbitMQConfig`, `InventorySyncConsumer`, `rabbitmq.consumer.js` | fixed+tested (M1/M3: DLQ, bounded retry, publisher confirms; M5: Notification consumer with retry queue, DLQ, Redis idempotency) |
| ARC-05 | P2 | Dead / misplaced code: Auth `Order`, `Inventory`, `InventoryService`, `EmailService`, `PaymentCallback`; Booking `DemoApplication` (second `@SpringBootApplication`), `BookingNotificationService`, `src/main/java/com/resources/db/schema-review.sql`; Renter `RankingServiceImpl`/`RankingWeights`/`HotelCandidate`/`RankedHotel`/`SearchContext` (unused copy of Booking's), `schema-*.sql` fragments; empty root file `docker`; `test.csv` files containing bcrypt hashes; Renter test class misnamed `BookingApplicationTests`. | grep for references | open |
| ARC-06 | P2 | Duplication: `NotificationClient` + 3 notification DTOs ×3, JWT filter/provider ×2, ranking ×2. Package `com.example.demo` / artifact names generic. | — | open |
| ARC-07 | P2 | Hard-coded `localhost` URLs (frontend/back-end links, service base URLs, payment callback). | `AccountSecurityService`, `application.properties` | open |
| ARC-08 | P2 | No Dockerfiles, compose only starts MySQL/Redis/RabbitMQ (no health checks), no CI, no metrics/tracing, logs unstructured. | repo root | open |
| ARC-09 | P2 | Tests: Booking 0, Auth 1 (context load, needs DB), Renter 3 (2 ranking unit tests + context load), Notification 5. No integration, concurrency or security tests. | baseline, §5 | open |

## 5. Baseline (2026-12-18, before any change)

Environment: Ubuntu 24.04 container, 4 vCPU, 15 GB RAM, OpenJDK 21.0.13, Maven 3.9.11, Node 22.23.5 / npm 10.9.9,
Docker 29.9.3 (daemon started manually), no k6 installed, MySQL/Redis/RabbitMQ only via Docker images.

| Service | `mvn package -DskipTests` | `mvn test` | Notes |
|---------|---------------------------|------------|-------|
| Auth_Service | OK | 1 test, 1 error (contextLoads needs MySQL) | starts against MySQL 8.4 (Google env vars required even though unused) |
| Booking_Service | OK | 0 tests | starts against MySQL 8.4 |
| Renter_Service | OK | 3 tests, 1 error (contextLoads needs MySQL), 2 pass | starts; RabbitMQ absence logged repeatedly |
| Notification_Service | n/a | 3 suites / 5 tests pass (jest) | `npm audit --omit=dev`: 10 vulns (1 critical, 6 high, 3 moderate) |

Coverage was not measured at baseline (no JaCoCo / jest coverage configured).
No frontend exists in the repository.
