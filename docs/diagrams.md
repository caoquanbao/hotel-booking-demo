# Diagrams

Checked against the code on branch `refactor/production-grade` (M9). Event names, queues and table names are copied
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
(`eventId`, `eventType`, `version`, `occurredAt`, `correlationId`, `payload`). Rejected messages go through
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
    R->>DB: UPDATE campaign_wallets SET balance = balance - price WHERE balance >= price
    R->>DB: INSERT wallet_ledger (reference click:<impressionId>, unique)
    R-->>FE: charged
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
| `booking_db` | hotels, room_types, room_inventory, bookings, payments, payment_callbacks, reviewer_profiles, reviews, hotel_rating_summary, inventory_sync_requests, outbox_events, processed_events, scheduler_locks |
| `renter_db` | hotels (read model), booking_records (read model), owner_notifications, campaigns, campaign_wallets, wallet_ledger, ad_impressions, ads_click_log, ads_auction_stats, hotel_payouts, payout_lines, renter_verifications, outbox_events, processed_events, scheduler_locks |
