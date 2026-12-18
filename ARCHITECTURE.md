# ARCHITECTURE

> Status: §1 describes the code as found at `48a0876`. §2 is the target design being implemented on
> `refactor/production-grade`; sections are marked **[implemented]** once the code matches.
> Detailed diagrams (sequence, ERD, deployment) are added in milestone M9 under `docs/diagrams/`.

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

## 2. Target architecture

```mermaid
flowchart LR
  client((Client / Swagger / k6)) --> gw[API Gateway :8000\nSpring Cloud Gateway\nJWT check · rate limit · correlation id · CORS]
  gw --> auth[Auth Service :8080]
  gw --> booking[Booking Service :8081]
  gw --> renter[Renter Service :8082]
  auth --> authdb[(auth_db)]
  booking --> bookingdb[(booking_db)]
  renter --> renterdb[(renter_db)]
  auth & booking & renter -- outbox relay --> ex{{RabbitMQ topic exchange hotel.events}}
  ex --> qb[booking queues] --> booking
  ex --> qr[renter queues] --> renter
  ex --> qn[notification queue] --> notif[Notification Service :3004]
  qb & qr & qn -. after retries .-> dlq[(DLQs)]
  booking & renter & gw & auth --> redis[(Redis\nrate limit · idempotency · cache)]
  notif --> redis
  auth -- JWKS --> booking & renter & gw & notif
```

Ports inside compose: the gateway is the only HTTP entry point published to the host by default.

### 2.1 Service responsibilities and data ownership

| Service | Owns (database) | Main responsibilities |
|---------|-----------------|-----------------------|
| Auth | `auth_db`: users, refresh_tokens, login_otps, password_reset_tokens, email_verification_tokens, security_events, service_clients, outbox | Registration, login, OTP challenge, refresh rotation, password flows, JWT issuing (RS256, JWKS), client-credentials tokens |
| Booking | `booking_db`: hotels, room_types, room_inventory (authoritative bookable stock), bookings, booking_status_history, payments, payment_callbacks, reviews, hotel_rating_summary, reviewer_profiles, outbox, processed_events | Search & ranking, booking lifecycle, pricing & commission snapshot, payments, expiry, completion, reviews & trust score |
| Renter | `renter_db`: hotel_partners (hotel → owner), partner_room_types, partner inventory sync log, campaigns, campaign_wallet, wallet_ledger, ad_impressions, ads_click_log, ads_auction_stats, hotel_quality (read model), payout_bookings_view (read model), hotel_payouts, payout_lines, renter_verifications, owner_notifications, outbox, processed_events | Partner onboarding/KYC, partner inventory feed, ads campaigns/auction/clicks/wallet, payouts, owner notifications |
| Notification | Redis keys only (idempotency) | Render & deliver e-mail/Telegram (dry-run unless enabled) from `notification.requested` events or authenticated HTTP |

Rule: a service never reads or writes another service's database. Data needed across boundaries travels
in versioned events (read models) — see ADR-0001.

### 2.2 Key flows (summary; full sequence diagrams in M9)

* **Booking** — validate → price (commission snapshot) → one conditional UPDATE reserves all nights (`updated == nights` or rollback) → insert booking `PENDING_PAYMENT` with `expires_at` → payment row → outbox `booking.created`.
* **Payment callback** — verify provider signature → load payment by order id → check amount/currency → conditional transition payment `PENDING→SUCCEEDED` → conditional transition booking `PENDING_PAYMENT→CONFIRMED` (if booking already expired/cancelled: payment marked `REFUND_PENDING`) → outbox events. Duplicate callbacks are no-ops.
* **Expiry** — scheduler selects due bookings with `SKIP LOCKED`, conditional transition `PENDING_PAYMENT→EXPIRED` and inventory release in the same transaction (exactly once).
* **Notifications / Renter side effects** — only via outbox events after commit; failures never roll back business state.
* **Ads click** — auction issues impression ids priced server-side; click charges `impression.price` with a conditional wallet UPDATE + ledger insert (unique reference) in one transaction.
* **Payout** — Renter builds payout candidates from `booking.completed/cancelled` events; batch guarded by a DB lock; one payout line per booking (unique).
