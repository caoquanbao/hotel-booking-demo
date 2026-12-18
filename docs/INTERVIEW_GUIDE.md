# Interview guide

How to present this project and answer deep-dive questions about it. Every claim here can be shown in the code or
in a test. The file references are there so you can open the code during the conversation.

## 1. Two-minute pitch

> A hotel booking backend: four Spring Boot 4 / Java 21 services plus a Node notification service, behind a Spring
> Cloud Gateway. Each service owns its MySQL schema. They communicate with events through a transactional outbox and
> RabbitMQ, so a failure in one service never loses a paid booking. The hard parts are correctness under concurrency:
> rooms are never oversold, a payment is confirmed exactly once, and an ad wallet never goes negative. There is also
> operability: one-command compose stack, CI that runs the whole stack, failure-injection scripts, Prometheus/Grafana
> and tracing. I started from an existing codebase with real P0 security holes and a shared database, audited it
> (AUDIT.md), and refactored it milestone by milestone with tests at every step.

Then show three things:

- `scripts/smoke-test.sh` running green
- one concurrency test
- the benchmark before/after table

## 2. Where the original code was dangerous (and what changed)

| Original problem (AUDIT id) | Fix | Proof |
|---|---|---|
| Anyone could confirm any booking as paid; unsigned callbacks defaulted to SUCCESS (SEC-01/02) | HMAC-verified callbacks, amount check, mock gateway only in dev/test with a prod startup guard | `BookingPaymentFlowTest`, `ProductionSafetyGuard` |
| Renter and Notification had no authentication; anyone could charge ad clicks at a client-chosen price (SEC-04/05/08) | JWKS resource servers everywhere; click price fixed server-side by the auction via single-use impressions | `AdsIntegrationTest` |
| OTP brute force: the failure counter was rolled back with the exception (SEC-06) | Verification returns an outcome instead of throwing, so the counters and cooldown commit (row locked `FOR UPDATE`); audit events in their own transaction; IP/e-mail limits in Redis with an in-memory fallback | Auth tests (`OtpChallengeService`) |
| One shared database, three conflicting `schema.sql` files (ARC-01) | `auth_db`, `booking_db`, `renter_db` with Flyway; read models from events | ADR-0001 |
| Synchronous HTTP to Notification inside DB transactions (ARC-03) | Outbox + RabbitMQ | failure injection F2 |

## 3. Deep-dive questions

### How do you prevent overbooking?
`room_inventory` has one row per room type per night with `total_rooms` and `reserved_rooms`, plus a DB `CHECK` keeping
`0 ≤ reserved ≤ total`. A booking runs one conditional `UPDATE … SET reserved_rooms = reserved_rooms + n WHERE
room_type_id = ? AND stay_date IN [in, out) AND total_rooms - reserved_rooms >= n AND status = 'OPEN'`. If the update
count is not equal to the number of nights, the transaction rolls back. It is all nights or none. There is no
read-then-write window, so no explicit lock is needed. Proof:

- `ConcurrencyTest` scenario A
- k6 run in BENCHMARK.md: 200 attempts for 10 rooms → exactly 10 bookings

*Why not optimistic locking with a version column?* Under contention it turns into retries. The conditional update
lets the database serialise on the row and answer "sold out" in one round trip.

### How is a payment confirmed exactly once?
The callback handler locks the booking and the payment (`FOR UPDATE`) and checks that the amount equals both the
payment and the booking price. It then moves the payment `PENDING→SUCCEEDED` and the booking
`PENDING_PAYMENT→CONFIRMED` with conditional updates. A duplicate callback finds `SUCCEEDED` and returns `DUPLICATE`.

If the booking expired while the customer was paying, the booking is **never revived**: the money is recorded as
`REFUND_PENDING` and ops get a `REFUND_REQUIRED` alert. Every callback is also audited in its own transaction, so
rejected ones leave a trace.

Code: `PaymentCallbackService`. Tests: `BookingPaymentFlowTest`, `ConcurrencyTest` scenarios B and D.

*Gotcha worth telling:* with JPA, loading the entity before the `SELECT … FOR UPDATE` in the same transaction
returns the stale cached instance. The code reads only the id first, then locks.

### Why a transactional outbox instead of publishing to RabbitMQ directly?
Publishing after commit can lose the event if the process dies in between. Publishing before commit can announce a
change that then rolls back. The outbox row is written in the same local transaction as the business change. A relay
publishes with publisher confirms and marks the row sent only after the broker confirms. That gives at-least-once
delivery, so consumers deduplicate on `eventId`:

- Java: `processed_events`, written in the same transaction as the effect
- Node: Redis `SET NX`

Show `scripts/failure-injection.sh` F1: RabbitMQ is stopped, a booking is paid, four events wait in the outbox, and
they are delivered after the restart.

### Saga: orchestration or choreography?
Choreography, because the flows are short and one-directional. Booking is the system of record for a booking.
Renter only builds read models (owner notifications, payout candidates), and Notification only sends messages.
Nothing downstream can reject a booking, so there is no compensation chain to coordinate. If refunds were automated,
a refund process with explicit states would be the first candidate for an orchestrator (ADR-0007).

### What happens with poison messages?
Java listeners retry 5 times with exponential backoff, then dead-letter to `<queue>.dlq` through `hotel.events.dlx`.

Notification uses a TTL retry queue (5 s, 10 s, 20 s, …). It acks the original message and re-publishes it with an
attempt header, then sends it to the DLQ after the maximum number of deliveries. Messages it cannot parse go straight
to the DLQ.

An alert fires when any DLQ is not empty. The runbook shows how to inspect, replay (shovel) and purge. Replay is safe
because consumers are idempotent.

### Why is the wallet in MySQL and not Redis?
The original code deducted from Redis first and then failed in the DB, so the two could disagree. Now there is one
source of truth:

- one conditional `UPDATE campaign_wallets SET balance = balance - p WHERE balance >= p`
- plus a `wallet_ledger` row with a unique `reference` (`click:<impressionId>`), in the same transaction

The balance can't go negative, a click can't be charged twice, and the ledger always reconciles with the balance.
Redis would only be worth adding with measured contention, and then as a cache, not the ledger.

### How does the ad auction work?
Candidates come from server data only: active campaigns in the city whose wallet can pay at least the floor price.
Ranking is `min(bid, balance) × quality`, where quality is based on rating with a prior for unrated hotels. The price
is generalised second price: the lowest amount that keeps the slot, rounded up to whole VND and clamped between the
floor and the advertiser's bid. Each hotel gets one slot.

The response contains impression ids. The click endpoint trusts nothing from the client except that id. The
impression is redeemed once (`clicked_at IS NULL`) and expires after 30 minutes (ADR-0005).

### How are payouts kept from being paid twice?
`payout_lines` has `booking_id` as its primary key. The monthly job runs under a DB lock (`scheduler_locks`) and builds
each hotel's payout in its own transaction with `INSERT … SELECT … WHERE NOT EXISTS`. Only `COMPLETED` bookings whose
check-out is at least 7 days old are included.

The commission is the snapshot taken at booking time, so it is computed once and never recomputed. Transfer references
are unique, and marking a payout paid is an admin action that records the bank reference (ADR-0006).

### Security model in one breath
Auth signs RS256 JWTs and publishes JWKS. Every service and the gateway validate issuer, audience and expiry. There
are two audiences: `hotel-booking-api` for users and `hotel-booking-internal` for service tokens with scopes such as
`notifications.send`. The gateway rejects bad tokens at the edge, but roles and ownership are checked again in each
service.

Other safeguards:

- refresh tokens rotate, and reuse revokes the whole token family
- KYC numbers are AES-GCM encrypted, and only the last 4 digits are stored in clear
- logs never contain tokens, OTPs or card/ID numbers
- the gateway strips client `X-Forwarded-*` headers, so rate limits can't be bypassed by spoofing an IP

### Tell me about a performance problem you found
Search took 3 s with one user and 14 s at p95 under 20 concurrent users on a 1k-hotel / 100k-booking dataset.
`EXPLAIN ANALYZE` showed the query aggregated the **whole** inventory table for the date range, and counted bookings
for every hotel, before filtering by city: about 600k rows per request.

I rewrote both aggregates as `LATERAL` derived tables correlated to the candidate room types and hotels, so they use
the existing composite indexes. The results are the same, and the same tests pass. Outcome: 707 ms → 29 ms per query,
and 1.6 → 82.5 req/s at p95 401 ms on the same machine. The point is method, not the number: dataset, measurement,
plan, change, re-measure (BENCHMARK.md).

### What does the gateway do, and why Spring Cloud Gateway?
It routes, validates JWTs against JWKS, rate-limits per IP in Redis, sets correlation ids, applies a CORS allow-list
and security headers, and blocks internal paths. Payment IPNs are never rate-limited.

Spring Cloud Gateway was chosen over nginx because JWKS validation and Redis token buckets are built in, and the team
already runs Spring. The cost is one more JVM (ADR-0008).

### How do you know it works end to end?
- `mvn verify`: 77 Java tests with Testcontainers (real MySQL, Redis, RabbitMQ)
- 36 Node tests
- `scripts/smoke-test.sh`: 18 checks through the gateway
- `scripts/failure-injection.sh`: 16 checks with RabbitMQ, Notification, Renter and Redis each stopped in turn

CI runs all of it, including building the images and starting the full stack.

## 4. Trade-offs to own (don't wait to be asked)

* **Eventual consistency.** The owner's notification and the payout read model lag the booking by the relay interval
  (500 ms) plus queue time. Acceptable for these use cases, not for inventory, which stays synchronous inside Booking.
* **Events with no consumer yet.** `booking.created`, `booking.expired`, `booking.payment_failed` and
  `payment.refund_required` are published for future consumers. RabbitMQ drops them as unroutable today; the humans
  who must act are told through notification events.
* **One MySQL instance** with three schemas and three users in compose: logical isolation, not physical.
* **Search** still returns and ranks every room type of a city in memory before paging, and uses `LIKE '%city%'` to
  stay compatible with the original API. Fine at 1k hotels; a city id and pre-aggregated popularity would come next.
* **The JWT key is generated at startup in dev**, so tokens die on restart. Prod needs a fixed key pair and a rotation
  procedure.

## 5. What I would do next (in order)

1. A refund workflow (provider refund API, states, reconciliation) consuming `payment.refund_required`.
2. Real payment provider sandbox integration and a daily reconciliation job against provider reports.
3. Prometheus metrics in the Node service; Alertmanager routing.
4. Key rotation for JWT and the KYC encryption key (re-encryption job).
5. Load tests for payment callbacks and the auction; larger datasets.

## 6. Honest limits

It is not production-ready, and you should say so plainly:

- payments are mocked
- payout transfers are manual or simulated
- bank verification is mocked
- it has never run in a real environment
- see FINAL_REPORT.md for the full list

What it does demonstrate: the design decisions, the invariants, and how each one is tested.
