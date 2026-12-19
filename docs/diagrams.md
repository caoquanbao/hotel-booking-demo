# Diagrams

Checked against the code on branch `refactor/production-grade` (M9; sections 5 and 7 updated and 8–12 added in M15). Event names, queues and table names are copied
from the source (`*Events.java`, `EventTopology`, `infra/rabbitmq/definitions.json`, Flyway migrations).

## 1. Deployment (docker compose)

```mermaid
flowchart TB
  subgraph host[Host]
    client((Client / k6 / curl))
  end
  client -->|8000| gw
  subgraph net[compose network: nothing else published]
    gw[gateway<br/>:8000, mgmt :8001]
    auth[auth :8080]
    booking[booking :8081]
    renter[renter :8082]
    notif[notification :3004]
    mysql[(mysql 8.4<br/>auth_db · booking_db · renter_db<br/>one user per schema)]
    redis[(redis 7)]
    mq[(rabbitmq 3.13)]
    init[rabbitmq-init<br/>one-shot topology import]
    subgraph obs[profile: observability, bound to 127.0.0.1]
      prom[prometheus :9090] --> graf[grafana :3001]
      otel[otel-collector] --> jaeger[jaeger :16686]
    end
  end
  gw --> auth & booking & renter
  gw --> redis
  auth --> mysql & redis & mq
  booking --> mysql & mq
  renter --> mysql & mq
  notif --> mq & redis
  init --> mq
  prom -. scrape .-> gw & auth & booking & renter & mq
  auth & booking & renter & gw -. OTLP traces .-> otel
```

## 2. Booking and payment

```mermaid
sequenceDiagram
  autonumber
  actor C as Customer
  participant G as Gateway
  participant B as Booking
  participant DB as booking_db
  participant P as Payment provider (mock in dev)
  participant MQ as RabbitMQ
  C->>G: POST /api/customer/bookings (JWT)
  G->>G: verify JWT (JWKS), rate limit
  G->>B: forward (X-Forwarded-For = real peer, X-Correlation-Id)
  B->>DB: BEGIN
  B->>DB: UPDATE room_inventory SET reserved_rooms = reserved_rooms + n<br/>WHERE room_type_id = ? AND stay_date in [in, out) AND free >= n AND OPEN
  alt updated rows != nights
    B->>DB: ROLLBACK
    B-->>C: 409 sold out
  else all nights reserved
    B->>DB: INSERT booking PENDING_PAYMENT (price + commission snapshot, hold_expires_at)
    B->>DB: INSERT payment PENDING, INSERT outbox booking.created
    B->>DB: COMMIT
    B-->>C: 201 bookingId, paymentUrl
  end
  C->>P: pay
  P->>G: IPN / callback (signed)
  G->>B: /api/payments/... (never rate limited)
  B->>B: verify HMAC signature
  B->>DB: lock booking, lock payment (FOR UPDATE), check amount == payment == booking final price
  alt payment PENDING and booking PENDING_PAYMENT
    B->>DB: payment SUCCEEDED, booking CONFIRMED,<br/>outbox booking.confirmed + notification.requested x2
  else payment already SUCCEEDED
    B-->>P: DUPLICATE (no-op)
  else booking expired or cancelled meanwhile
    B->>DB: payment REFUND_PENDING, outbox payment.refund_required + REFUND_REQUIRED ops alert
  end
  Note over B,DB: every callback is also written to payment_callbacks in its own transaction
  B--)MQ: outbox relay publishes after commit (publisher confirms)
```

## 3. Booking state machine

```mermaid
stateDiagram-v2
  [*] --> PENDING_PAYMENT: create (inventory held)
  PENDING_PAYMENT --> CONFIRMED: payment succeeded
  PENDING_PAYMENT --> PAYMENT_FAILED: payment failed (release)
  PENDING_PAYMENT --> EXPIRED: hold timeout job (release)
  PENDING_PAYMENT --> CANCELLED: customer cancels (release)
  CONFIRMED --> CANCELLED: customer cancels (release, refund required)
  CONFIRMED --> COMPLETED: completion job after check-out
  COMPLETED --> [*]
```

Every transition is a conditional `UPDATE ... WHERE status = <expected>`; inventory is released only by the
transition that succeeds, so it is released at most once (invariant 3). Payment states: `PENDING`, `SUCCEEDED`,
`FAILED`, `CANCELLED`, `EXPIRED`, `REFUND_PENDING`.

## 4. Events

All events go to the topic exchange `hotel.events` with routing key = event type, inside an envelope
(`eventId`, `eventType`, `eventVersion`, `occurredAt`, `producer`, `correlationId`, `traceId`, `aggregateType`,
`aggregateId`, `payload`; record `EventEnvelope`). Consumers ignore unknown fields; an invalid payload is rejected
without requeue and dead-lettered. Rejected messages go through
`hotel.events.dlx` to `<queue>.dlq`.

```mermaid
flowchart LR
  A[Auth] -- auth.user.registered --> q1[booking.auth-events] --> B2[Booking: reviewer profile]
  B[Booking] -- catalog.hotel.upserted<br/>catalog.hotel.rating_updated --> q2[renter.catalog-events] --> R1[Renter: hotels read model]
  B -- booking.confirmed / cancelled / completed --> q3[renter.booking-events] --> R2[Renter: booking_records,<br/>owner notification, payouts]
  A & B & R[Renter] -- notification.requested --> q4[notification.requests] --> N[Notification]
  q4 -. failure, TTL backoff .-> q4r[notification.requests.retry] -. dead-letter back .-> q4
```

| Event | Producer | Consumer |
|---|---|---|
| `auth.user.registered` | Auth | Booking (`booking.auth-events`) |
| `catalog.hotel.upserted`, `catalog.hotel.rating_updated` | Booking | Renter (`renter.catalog-events`) |
| `booking.confirmed`, `booking.cancelled`, `booking.completed` | Booking | Renter (`renter.booking-events`) |
| `notification.requested` (e-mail / ops alert) | Auth, Booking, Renter | Notification (`notification.requests`) |
| `booking.created`, `booking.expired`, `booking.payment_failed`, `payment.refund_required` | Booking | none yet: published for future consumers (refund integration, analytics); RabbitMQ drops them as unroutable and the relay logs a warning. People are informed through `notification.requested` written in the same transaction: customer e-mail on expiry, ops alerts `PAYMENT_FAILED` and `REFUND_REQUIRED`. |

Consumers record `eventId` in `processed_events` (Java) or a Redis key (Notification) in the same unit of work as
their effect, so redelivery is harmless.

## 5. Ads: auction and click

```mermaid
sequenceDiagram
  autonumber
  participant FE as Search page
  participant R as Renter
  participant DB as renter_db
  FE->>R: POST /ads/auction/run {city, topN} (public)
  R->>DB: active campaigns in city with wallet balance >= floor (server data only)
  R->>R: rank = min(bid, balance) x quality; second-price click price (GSP), one ad per hotel
  R->>DB: INSERT ad_impressions (uuid, campaign, click_price, expires_at)
  R-->>FE: impressionIds
  FE->>R: POST /ads/click {impressionId}
  R->>DB: UPDATE ad_impressions SET clicked_at = now WHERE id = ? AND clicked_at IS NULL AND not expired
  alt first click
    R->>DB: SELECT balance FROM campaign_wallets WHERE campaign_id = ? FOR UPDATE
    R->>DB: INSERT IGNORE campaign_daily_spend (campaign, business day in renter.zone)
    R->>DB: UPDATE campaign_daily_spend SET spent = spent + price WHERE spent + price <= daily_budget
    R->>DB: UPDATE campaign_wallets SET balance = balance - price WHERE balance >= price
    R->>DB: INSERT wallet_ledger (reference click:<impressionId>, unique)
    R-->>FE: charged (or logged as not charged: balance / daily budget exhausted)
  else repeated / expired / unknown
    R-->>FE: duplicate (200) / 410 / 404
  end
```

## 6. Payouts

```mermaid
flowchart LR
  ev[booking.completed / cancelled events] --> br[(booking_records<br/>commission snapshot)]
  job[PayoutJob monthly, DbLock] --> sel{COMPLETED and<br/>check_out <= today - 7d<br/>and no payout line}
  br --> sel
  sel --> hp[(hotel_payouts PENDING)]
  sel --> pl[(payout_lines, PK booking_id)]
  hp -->|admin mark-paid with bank reference| paid[PAID]
  hp -->|mark-failed| failed[FAILED] -->|retry| hp
```

## 7. Data ownership

| Database | Tables |
|---|---|
| `auth_db` | users, refresh_tokens, login_otps, password_reset_tokens, email_verification_tokens, security_events, outbox_events, processed_events, scheduler_locks |
| `booking_db` | hotels, room_types, room_inventory, bookings, payments, payment_callbacks, refunds, reviewer_profiles, reviews, hotel_rating_summary, inventory_sync_requests, outbox_events, processed_events, scheduler_locks |
| `renter_db` | hotels (read model), booking_records (read model), owner_notifications, campaigns, campaign_wallets, campaign_daily_spend, wallet_ledger, ad_impressions, ads_click_log, ads_auction_stats, hotel_payouts, payout_lines, renter_verifications, outbox_events, processed_events, scheduler_locks |

## 8. Entity-relationship diagrams (one per database)

Key columns only; full definitions are in each service's `src/main/resources/db/migration`. There are no foreign keys
across databases: ids from another service (`user_id`, Renter's `hotel_id`, `booking_id`) are plain values filled from
tokens or events. Every database also has `outbox_events`, `processed_events` and `scheduler_locks` (platform-common).

### auth_db

```mermaid
erDiagram
  users ||--o{ refresh_tokens : "rotates (family_id)"
  users ||--o{ login_otps : "step-up challenge"
  users ||--o{ password_reset_tokens : ""
  users ||--o{ email_verification_tokens : ""
  users ||--o{ security_events : "audit"
  users {
    BIGINT id PK
    VARCHAR email UK
    VARCHAR password_hash "NULL for Google-only"
    VARCHAR role "USER OWNER ADMIN"
    BIGINT token_version "bump revokes access tokens"
    INT failed_password_attempts
    TIMESTAMP lock_until
  }
  refresh_tokens {
    BIGINT id PK
    CHAR token_hash UK
    CHAR family_id
    TIMESTAMP revoked_at
    VARCHAR revoked_reason "ROTATED LOGOUT REUSE_DETECTED"
  }
  login_otps {
    BIGINT id PK
    CHAR challenge_hash
    CHAR otp_hash "HMAC keyed per user"
    INT failed_attempts
    TIMESTAMP used_at
  }
```

### booking_db

```mermaid
erDiagram
  hotels ||--o{ room_types : has
  room_types ||--o{ room_inventory : "one row per date"
  hotels ||--o{ bookings : ""
  room_types ||--o{ bookings : ""
  bookings ||--o| payments : "UK booking_id"
  payments ||--o| refunds : "at most one (UK payment_id)"
  hotels ||--o{ reviews : ""
  hotels ||--o| hotel_rating_summary : ""
  room_inventory {
    BIGINT room_type_id FK
    DATE stay_date "UK with room_type_id"
    INT total_rooms
    INT reserved_rooms "CHECK 0..total_rooms"
    VARCHAR status "OPEN CLOSED"
  }
  bookings {
    BIGINT id PK
    BIGINT user_id "Auth id, no FK"
    DATE check_in
    DATE check_out
    INT rooms
    DECIMAL final_price
    DECIMAL commission_amount "snapshot for payout"
    VARCHAR status
    VARCHAR idempotency_key "UK with user_id"
    TIMESTAMP hold_expires_at
  }
  payments {
    BIGINT id PK
    VARCHAR order_id UK
    DECIMAL amount
    VARCHAR status "PENDING SUCCEEDED FAILED CANCELLED EXPIRED REFUND_PENDING"
    VARCHAR provider_txn_id
  }
  refunds {
    BIGINT payment_id UK
    DECIMAL paid_amount
    INT refund_percent
    DECIMAL refund_amount "CHECK <= paid"
    VARCHAR reason_code
    VARCHAR status "PENDING NOT_REFUNDABLE"
  }
  reviewer_profiles {
    BIGINT user_id PK "from user.registered"
    INT total_bookings
    INT verified_stays
  }
  payment_callbacks {
    BIGINT id PK
    BOOLEAN signature_valid
    VARCHAR outcome "audit of every callback"
  }
```

### renter_db

```mermaid
erDiagram
  campaigns ||--|| campaign_wallets : "balance"
  campaigns ||--o{ campaign_daily_spend : "one row per business day"
  campaigns ||--o{ wallet_ledger : "every balance change"
  campaigns ||--o{ ad_impressions : "auction result"
  ad_impressions ||--o{ ads_click_log : ""
  hotel_payouts ||--o{ payout_lines : ""
  booking_records ||--o| payout_lines : "PK booking_id"
  hotels ||--o{ campaigns : "read model of Booking hotels"
  campaign_wallets {
    BIGINT campaign_id PK
    DECIMAL balance "CHECK >= 0"
    DECIMAL spent_total
  }
  campaign_daily_spend {
    BIGINT campaign_id PK
    DATE spend_date PK
    DECIMAL spent "<= daily_budget"
  }
  wallet_ledger {
    BIGINT id PK
    VARCHAR entry_type "FUND CLICK_CHARGE"
    DECIMAL amount
    VARCHAR reference UK
  }
  ad_impressions {
    CHAR id PK
    DECIMAL click_price "server-side GSP"
    TIMESTAMP clicked_at "single use"
  }
  booking_records {
    BIGINT booking_id PK "read model from events"
    DECIMAL commission_amount
    VARCHAR status
  }
  hotel_payouts {
    BIGINT id PK
    VARCHAR status "PENDING PROCESSING PAID FAILED"
    VARCHAR transfer_reference
  }
  renter_verifications {
    BIGINT id PK
    VARCHAR cccd_encrypted
    VARCHAR bank_account_encrypted
  }
```

## 9. Authentication and refresh-token rotation

```mermaid
sequenceDiagram
  autonumber
  actor U as User
  participant G as Gateway
  participant A as Auth
  participant DB as auth_db
  participant S as Booking / Renter
  U->>G: POST /api/auth/login {email, password}
  G->>A: forward (rate limit per client + per e-mail in Auth)
  A->>DB: check lock_until, verify BCrypt hash, persist failure counter
  alt account flagged OTP_REQUIRED (e.g. after a lockout)
    A->>DB: INSERT login_otps (HMAC otp, challenge hash); outbox LOGIN_OTP e-mail
    A-->>U: 403 OTP_REQUIRED {challengeId}
    U->>A: POST /api/auth/verify-otp {challengeId, otp}
  end
  A->>DB: INSERT refresh_tokens (hash, new family_id)
  A-->>U: access JWT (RS256, kid, iss, aud, jti, token_version, 15 min) + refresh token
  U->>G: API call with Bearer access JWT
  G->>G: verify signature via JWKS, issuer, audience, expiry
  G->>S: forward; service verifies the JWT again and checks ownership
  U->>A: POST /api/auth/refresh {refreshToken}
  A->>DB: SELECT ... FOR UPDATE by token_hash
  alt active
    A->>DB: revoke ROTATED + INSERT successor in same family
    A-->>U: new access + refresh token
  else already ROTATED (replay / theft)
    A->>DB: revoke whole family (REUSE_DETECTED), security_events
    A-->>U: 401
  end
```

## 10. Booking expiration

```mermaid
sequenceDiagram
  autonumber
  participant J as BookingLifecycleJobs (every 30 s, each instance)
  participant B as BookingCommandService
  participant DB as booking_db
  participant MQ as outbox → RabbitMQ
  J->>DB: ids of PENDING_PAYMENT with hold_expires_at < now
  loop each id, own transaction
    J->>B: expire(id)
    B->>DB: SELECT booking FOR UPDATE
    B->>DB: UPDATE bookings SET status = EXPIRED WHERE id = ? AND status = PENDING_PAYMENT AND hold_expires_at < now
    alt 1 row (this actor won)
      B->>DB: release all nights (reserved_rooms - n, guarded >= n)
      B->>DB: payment PENDING → EXPIRED
      B->>DB: INSERT outbox booking.expired
    else 0 rows (paid, cancelled or expired by another instance)
      B-->>J: false, nothing released
    end
  end
  Note over B,DB: A success callback arriving later finds the booking EXPIRED:<br/>payment recorded, REFUND_PENDING, refunds row at 100 % (section 12).
```

## 11. Transactional outbox

```mermaid
sequenceDiagram
  autonumber
  participant S as Service (business tx)
  participant DB as service db
  participant R as OutboxRelay (every instance)
  participant MQ as RabbitMQ hotel.events
  participant C as Consumer
  participant CDB as consumer db / Redis
  S->>DB: BEGIN; business change; INSERT outbox_events (PENDING, event id, version, correlation id); COMMIT
  loop every poll
    R->>DB: SELECT ... WHERE status = PENDING AND next_attempt_at <= now FOR UPDATE SKIP LOCKED LIMIT n
    R->>MQ: publish (persistent, mandatory) and wait for confirm
    alt confirmed
      R->>DB: status = PUBLISHED
    else nack / timeout / unroutable
      R->>DB: attempts + 1, next_attempt_at = now + capped backoff (stays PENDING; counted as stuck after maxAttempts)
    end
  end
  MQ->>C: deliver (manual ack)
  C->>CDB: INSERT processed_events (event_id, consumer) + effect in one tx (Redis SET NX in Notification)
  alt duplicate
    C->>MQ: ack, no effect
  else failure
    C->>MQ: reject → retry (Notification: retry queue with TTL) → <queue>.dlq after the limit
  end
```

## 12. Cancellation and refund

```mermaid
sequenceDiagram
  autonumber
  actor C as Customer
  participant B as Booking
  participant P as RefundPolicy (booking.refund-policy)
  participant DB as booking_db
  C->>B: POST /api/customer/bookings/{id}/cancel
  B->>DB: lock booking; conditional status change → CANCELLED (PENDING_PAYMENT or CONFIRMED before check-out)
  B->>DB: release all nights once
  alt booking was paid
    B->>P: forCancellation(check-in date, now)
    P-->>B: percent (>=48h 100, 24-48h 50, else 0), amounts rounded down
    B->>DB: payment SUCCEEDED → REFUND_PENDING (conditional)
    B->>DB: INSERT refunds (UK payment_id, CHECK refund <= paid, refund + retained = paid)
    B->>DB: INSERT outbox payment.refund_required (ops alert) + booking.cancelled
  end
  B-->>C: status, refundPercent, refundAmount, retainedAmount, rule
  Note over DB: Renter receives booking.cancelled: the booking never becomes payout-eligible.
```
