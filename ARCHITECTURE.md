# ARCHITECTURE

> §1 describes the code as found at `48a0876`, before the refactor. §2 describes the code on
> `refactor/production-grade` as of M9 and was checked against it. Detailed diagrams: [docs/diagrams.md](docs/diagrams.md).

## 1. Current architecture (before refactor)

```mermaid
flowchart LR
  client((Client)) --> auth[Auth_Service :8080]
  client --> booking[Booking_Service :8081]
  client --> renter[Renter_Service :8082\nNO AUTH]
  client --> notif[Notification_Service :3004\nNO AUTH]
  auth -- HTTP in TX --> notif
  booking -- HTTP in TX --> notif
  booking -- HTTP in TX --> renter
  renter -- HTTP --> notif
  renter -- inventory.sync --> mq[(RabbitMQ)] --> renter
  renter --> redis[(Redis wallet cache)]
  auth & booking & renter --> db[(ONE MySQL DB hotel_booking\n3 conflicting schema.sql)]
```

* All three Spring services share one database and each runs its own `schema.sql` on startup.
* Booking authenticates users by reading Auth's `users` table; Renter's payout reads Booking's `bookings` table.
* JWT: one HS256 secret shared by Auth and Booking; Renter and Notification have no authentication.
* Notifications are synchronous HTTP calls without timeouts, several of them inside DB transactions.
* RabbitMQ is used only for partner inventory sync (no DLQ). Notification's AMQP consumer is a stub.

## 2. Architecture after the refactor

```mermaid
flowchart LR
  client((Client)) --> gw[API Gateway :8000\nSpring Cloud Gateway\nJWT check · Redis rate limit · circuit breakers · correlation id · CORS]
  gw --> auth[Auth :8080]
  gw --> booking[Booking :8081]
  gw --> renter[Renter :8082]
  auth --> authdb[(auth_db)]
  booking --> bookingdb[(booking_db)]
  renter --> renterdb[(renter_db)]
  auth & booking & renter -- outbox relay --> ex{{RabbitMQ topic exchange hotel.events}}
  ex --> qb[booking.auth-events] --> booking
  ex --> qr[renter.catalog-events\nrenter.booking-events] --> renter
  ex --> qn[notification.requests] --> notif[Notification :3004]
  qb & qr & qn -. after retries .-> dlq[(DLQs)]
  gw & auth --> redis[(Redis\ngateway rate limit · login throttling)]
  notif --> redis2[(Redis\nidempotency keys)]
  auth -- JWKS --> booking & renter & gw & notif
```

Only the gateway is published in compose. Notification is not routed: its HTTP API accepts only Auth client-credentials
tokens, and its main input is the `notification.requests` queue. Booking and Renter do not use Redis: the database is
the source of truth for inventory and wallets.

### 2.1 Service responsibilities and data ownership

| Service | Owns (database) | Main responsibilities |
|---------|-----------------|-----------------------|
| Auth | `auth_db`: users, refresh_tokens, login_otps, password_reset_tokens, email_verification_tokens, security_events, outbox_events, processed_events, scheduler_locks | Registration, login + OTP challenge, refresh rotation with reuse detection, password flows, RS256 JWT + JWKS, client-credentials tokens (service clients configured from the environment) |
| Booking | `booking_db`: hotels, room_types, room_inventory (authoritative stock), bookings, payments, payment_callbacks, refunds, reviews, reviewer_profiles, hotel_rating_summary, inventory_sync_requests, outbox_events, processed_events, scheduler_locks | Catalogue, search & ranking, booking lifecycle and jobs (expiry, completion), pricing + commission snapshot, payment callbacks, configurable refund policy + refund audit (ADR-0011), reviews & trust score, partner inventory sync (`/api/v1/partners/inventory/sync`, ADR-0003) |
| Renter | `renter_db`: hotels and booking_records (read models from events), owner_notifications, campaigns, campaign_wallets, campaign_daily_spend, wallet_ledger, ad_impressions, ads_click_log, ads_auction_stats, hotel_payouts, payout_lines, renter_verifications, outbox_events, processed_events, scheduler_locks | Owner notifications, ad campaigns + wallet ledger, server-side auction and click charging, payouts, partner verification (KYC encrypted with AES-256-GCM) |
| Notification | Redis keys only | Render and deliver e-mail/Telegram (dry-run unless enabled) from `notification.requested` events, retry queue + DLQ, idempotency |
| Gateway | none | Routing, edge JWT validation, rate limits, header hygiene (ADR-0008), one Resilience4j circuit breaker per upstream with a JSON 503 fallback (ADR-0013) |

Rule: a service never reads or writes another service's database (invariant 10). Data needed across boundaries travels
in versioned events and is kept as a read model (ADR-0001, ADR-0007). Event catalogue: [docs/diagrams.md §4](docs/diagrams.md#4-events).

### 2.2 Key flows

* **Booking** — validate → price (commission snapshot) → one conditional UPDATE reserves all nights (`updated == nights`
  or rollback) → booking `PENDING_PAYMENT` with `hold_expires_at` → payment row → outbox `booking.created`, all in one
  transaction. Optional idempotency key per user.
* **Payment callback** — verify the provider signature → lock booking and payment → amount must equal payment and
  booking price → conditional transitions payment `PENDING→SUCCEEDED`, booking `PENDING_PAYMENT→CONFIRMED` → outbox
  `booking.confirmed` + customer e-mails. If the booking already expired or was cancelled: payment `REFUND_PENDING`,
  `payment.refund_required` and a `REFUND_REQUIRED` ops alert. Duplicates are no-ops; every callback is audited.
* **Expiry / completion** — scheduled jobs (DB lock) move due bookings with conditional transitions; inventory is released
  only by the transition that wins (exactly once).
* **Side effects** — only via outbox events after commit; a failing consumer never rolls back business state
  (verified by `scripts/failure-injection.sh`).
* **Ads** — the auction prices impressions server-side (GSP on bid × quality, capped by wallet balance and by what is left
  of today's daily budget); a click redeems the impression once, locks the wallet row, adds to the `campaign_daily_spend`
  row of the business day (`renter.zone`, default Asia/Ho_Chi_Minh, no rollover) and charges the wallet with a conditional
  UPDATE + unique ledger row (ADR-0005, ADR-0012).
* **Cancellation and refunds** — a cancel releases the nights once; for a paid booking `RefundPolicy` computes the refund
  from the configured tiers (demo: ≥48 h 100 %, 24–48 h 50 %, otherwise 0 %; unfulfilled paid bookings 100 %), writes one
  `refunds` row per payment (never above the paid amount) and an ops alert. Paying the money back is manual (no provider
  refund API). Cancelled bookings never become payout-eligible (ADR-0011).
* **Payouts** — Renter keeps `booking_records` from booking events; a monthly job (DB lock) creates one payout per hotel
  with one line per eligible booking (`COMPLETED`, check-out at least 7 days ago); admins mark payouts paid with the bank
  reference (ADR-0006).

### 2.3 Cross-cutting

* Security: RS256 JWT from Auth, verified by every service and the gateway against JWKS (issuer, audience, expiry);
  roles and ownership checked in the services. Mock payments and simulated payouts exist only in `dev`/`test`;
  `prod` refuses to start with them.
* Observability: JSON logs with correlation id and trace id, Micrometer metrics on `/actuator/prometheus` and prom-client
  metrics on Notification `/metrics`, OTLP traces via the collector to Jaeger (HTTP hops only; the RabbitMQ hop and
  Notification are not traced, AUDIT ARC-19), Prometheus alert rules with runbooks (ADR-0009).
* Outbox relay: claims rows at READ COMMITTED with `SKIP LOCKED`, so a slow or unreachable broker never blocks business
  transactions (AUDIT ARC-20); events stay `PENDING` with capped backoff until delivered.
* Delivery: non-root images with memory limits, compose with healthchecks, GitHub Actions running unit/integration tests,
  static checks (gitleaks, shellcheck, promtool, ESLint) and, against the whole stack, the smoke test, failure injection,
  crash/restart resilience and the observability check.
