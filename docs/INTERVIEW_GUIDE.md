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
- `mvn verify`: 102 Java tests with Testcontainers (real MySQL, Redis, RabbitMQ), including a 1,000-requests-for-10-rooms race
- 37 Node tests
- `scripts/smoke-test.sh`: 18 checks through the gateway
- `scripts/failure-injection.sh`: 16 checks with RabbitMQ, Notification, Renter and Redis each stopped in turn
- `scripts/resilience-test.sh`: 23 checks (MySQL restart, SIGKILL of Booking/Renter, duplicate and poison events, two Renter instances)
- `scripts/observability-check.sh`: 13 checks (a booking for traffic, Prometheus targets/metrics, Grafana dashboard, a gateway → booking trace in Jaeger)

CI runs all of it, including building the images and starting the full stack. ACCEPTANCE_MATRIX.md maps every
requirement to the test that proves it, and says plainly which ones are only partial or blocked.

### Tell me about a bug the tests found that code review missed
Two good ones, both found by running the system rather than reading it:

* **A broker outage blocked bookings (AUDIT ARC-20).** CI's failure-injection run failed once: with RabbitMQ stopped, the
  mock payment got a 503 after 15 s. The outbox relay claims rows with `SELECT … FOR UPDATE SKIP LOCKED` and kept that
  transaction open while `send()` waited for the dead broker. At MySQL's default REPEATABLE READ, the locking read also
  takes *gap* locks, and every new outbox row (`PENDING`, `published_at NULL`) lands in that gap, so every business
  transaction that writes an event waited on the relay. It had passed earlier only by timing. Fix: the relay runs at READ
  COMMITTED (record locks only), stops a batch at the first broker failure, and the AMQP connect timeout is 5 s.
  `OutboxRelayLockingTest` reproduces it on a real MySQL and fails on the old code.
* **Stale DNS in the gateway (ARC-12).** After a container restart, the gateway kept connecting to the old IP for up to
  10 minutes, because Reactor Netty caches DNS answers for the record TTL. The SIGKILL test found it; the resolver
  cache is now capped at 5 s.

Lesson: invariants that depend on locking and timing need real infrastructure in the tests, and flaky CI is a signal,
not noise.

### How does the daily budget reset without a reset job?
There is no counter to reset. Spend is stored per `(campaign, business day)` in `campaign_daily_spend`, where the day
is computed in the configured zone (default Asia/Ho_Chi_Minh). A new day simply means a new row, so nothing rolls over,
and a restart or a second instance sees the same row. A click locks the wallet row first, then upserts the day row
with a conditional `spent + price <= daily_budget`, then debits the wallet. Locking the wallet first avoids the
deadlock that `INSERT IGNORE` followed by `UPDATE` produces between two transactions on a fresh day row. Tests use a
mutable clock to cross midnight (ADR-0012).

### How do refunds work?
The policy is configuration, in one place (`booking.refund-policy`): the shipped demo values are 100 % at ≥48 h before
check-in, 50 % at 24–48 h, 0 % later, and 100 % when a payment arrives for a booking that already expired. The decision
is written to a `refunds` table. There is one row per payment (unique), and CHECK constraints enforce refund ≤ paid and
refund + retained = paid. The booking leaves the payout pipeline. Paying the money back is a manual ops step, because
no provider refund API is in scope (ADR-0011).

## 4. Trade-offs to own (don't wait to be asked)

* **Eventual consistency.** The owner's notification and the payout read model lag the booking by the relay interval
  (500 ms) plus queue time. Acceptable for these use cases, not for inventory, which stays synchronous inside Booking.
* **Events with no consumer yet.** `booking.created`, `booking.expired`, `booking.payment_failed` and
  `payment.refund_required` are published for future consumers. RabbitMQ drops them as unroutable today; the humans
  who must act are told through notification events.
* **One MySQL instance** with three schemas and three users in compose: logical isolation, not physical.
* **Search** still returns and ranks every room type of a city in memory before paging, and uses `LIKE '%city%'` to
  stay compatible with the original API. Measured: 129 req/s at 1k hotels, 17.8 req/s with 10k room types in one city
  (BENCHMARK.md). A city id and a pre-aggregated availability read model would come next.
* **The JWT key is generated at startup in dev**, so tokens die on restart. Prod needs a fixed key pair and a rotation
  procedure.

## 5. What I would do next (in order)

1. Refund execution through a provider refund API, plus reconciliation against provider reports.
2. Real payment provider sandbox integration.
3. Trace propagation across RabbitMQ and an OpenTelemetry SDK in the Node service (ARC-19); Alertmanager routing.
4. Key rotation for JWT and the KYC encryption key (re-encryption job).
5. An availability read model for search in large cities; a Maven dependency scanner in CI.

## 6. Honest limits

It is not production-ready, and you should say so plainly:

- payments are mocked
- payout transfers are manual or simulated
- bank verification is mocked
- Google login is untested (no client credentials)
- it has never run in a real environment
- see FINAL_REPORT.md for the full list

What it does demonstrate: the design decisions, the invariants, and how each one is tested.
