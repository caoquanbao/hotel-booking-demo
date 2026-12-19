# Hotel Booking — microservices backend

A hotel booking backend made of four Spring Boot services, a Node notification service and a Spring Cloud Gateway.
It covers search and ranking, multi-night room reservation, payments, reviews, partner inventory, sponsored ads with a
prepaid wallet, partner payouts and partner verification (KYC).

This is a portfolio project. It runs locally with `docker compose` and has automated tests, failure-injection checks
and measured benchmarks. It is **not** production-ready. [FINAL_REPORT.md](FINAL_REPORT.md) and
[docs/runbooks/deployment.md](docs/runbooks/deployment.md) list what is missing.

## Architecture

```mermaid
flowchart LR
  client((Client)) -->|":8000 only"| gw[API Gateway<br/>Spring Cloud Gateway]
  gw --> auth[Auth :8080]
  gw --> booking[Booking :8081]
  gw --> renter[Renter :8082]
  auth --> authdb[(auth_db)]
  booking --> bookingdb[(booking_db)]
  renter --> renterdb[(renter_db)]
  auth & booking & renter -- transactional outbox --> mq{{RabbitMQ<br/>hotel.events}}
  mq --> booking & renter
  mq --> notif[Notification :3004<br/>Node / Express]
  gw & auth --> redis[(Redis)]
  notif --> redis
  auth -. JWKS .-> gw & booking & renter & notif
```

| Service | Owns | Responsibilities |
|---|---|---|
| **Auth** (`Auth_Service`) | `auth_db` | Registration, login with OTP challenge, refresh-token rotation with reuse detection, password flows, RS256 JWT + JWKS, client-credentials tokens for services and partners |
| **Booking** (`Booking_Service`) | `booking_db` | Hotel catalogue, authoritative room inventory, search and ranking, booking lifecycle, pricing and commission snapshot, MoMo/VNPay callbacks (mock gateway in dev/test), reviews and trust score, partner inventory sync |
| **Renter** (`Renter_Service`) | `renter_db` | Owner notifications, ad campaigns with a ledgered wallet, server-side ad auction and click charging, monthly payouts from a booking read model, partner verification with encrypted KYC |
| **Notification** (`Notification_Service`) | Redis keys only | E-mail and Telegram rendering and delivery (dry-run unless enabled), consumed from RabbitMQ with retry, DLQ and idempotency |
| **Gateway** (`Api_Gateway`) | — | Single public entry point: routing, edge JWT check, Redis rate limits, CORS, security headers, correlation ids |

The services share no database. Data that crosses a boundary travels as versioned events written to an outbox in the
same transaction as the change. Delivery is at least once, and consumers are idempotent. Diagrams and flows:
[docs/diagrams.md](docs/diagrams.md). Design decisions: [docs/adr/](docs/adr/README.md).

## Quick start

Requirements: Docker with Compose v2, JDK 21, Maven 3.9, `curl` and `jq`. Node 22 is needed only to run the
Notification tests.

```bash
./scripts/generate-dev-env.sh                       # .env with random local secrets (gitignored)
mvn -B -DskipTests package                          # images package these jars
docker compose up -d --build --wait                 # the gateway is the only published port: http://localhost:8000
./scripts/smoke-test.sh                             # 18 end-to-end checks through the gateway
./scripts/failure-injection.sh                      # stops RabbitMQ / Notification / Renter / Redis one at a time
./scripts/resilience-test.sh                        # MySQL restart, SIGKILL crashes, duplicate/poison events, 2 Renter instances
```

Add `--profile observability` (and set `TRACING_EXPORT_ENABLED=true` in `.env`) to get:

- Prometheus at http://localhost:9090
- Grafana at http://localhost:3001 (user `admin`, password from `.env`)
- Jaeger at http://localhost:16686

The stack runs the `dev` profile:

- a mock payment gateway
- simulated payouts
- mock bank verification
- a JWT key generated at startup
- seeded demo data

## Demo walkthrough

The seeded accounts use password `Demo@12345` (`DEV_SEED_PASSWORD`):

| Account | Role | What it has |
|---|---|---|
| `normal@test.com` | USER | — |
| `user2@test.com` | USER | — |
| `otp@test.com` | USER | Login needs an e-mailed OTP |
| `owner@test.com` | OWNER | Owns hotels 1 and 2 |
| `owner2@test.com` | OWNER | Owns hotel 3 |
| `admin@test.com` | ADMIN | — |

```bash
B=http://localhost:8000
TOKEN=$(curl -s $B/api/auth/login -H 'content-type: application/json' \
  -d '{"email":"normal@test.com","password":"Demo@12345"}' | jq -r .accessToken)

# search (public)
curl -s $B/api/customer/hotels/search -H 'content-type: application/json' \
  -d "{\"location\":\"Hanoi\",\"checkIn\":\"$(date -u -d '+7 day' +%F)\",\"checkOut\":\"$(date -u -d '+9 day' +%F)\"}" | jq '.[0:3]'

# book: holds inventory for every night, returns a payment URL
BOOKING=$(curl -s $B/api/customer/bookings -H "authorization: Bearer $TOKEN" -H 'content-type: application/json' \
  -d "{\"hotelId\":1,\"roomTypeId\":1,\"checkIn\":\"$(date -u -d '+7 day' +%F)\",\"checkOut\":\"$(date -u -d '+9 day' +%F)\",\"rooms\":1,\"guestCount\":2,\"paymentMethod\":\"VNPAY\"}")
echo "$BOOKING" | jq '{bookingId, status, final_price, commission, paymentOrderId}'

# pay with the mock gateway (dev only): a signed callback confirms the booking; repeating it is a no-op
ORDER=$(echo "$BOOKING" | jq -r .paymentOrderId)
curl -s -X POST "$B/api/mock-payments/vnpay/$ORDER/complete?result=success" | jq
curl -s -X POST "$B/api/mock-payments/vnpay/$ORDER/complete?result=success" | jq   # "DUPLICATE"
```

The confirmation then flows through the outbox and RabbitMQ:

- Renter records the booking for payouts and creates an owner notification. Check it with `GET /renter/notifications?hotelId=1` using the `owner@test.com` token.
- Notification logs dry-run e-mails for the booking confirmation and the payment.

OpenAPI for each service is at `/v3/api-docs` on the service; it is not routed through the gateway.

## Tests and results

| What | How | Result (last local run) |
|---|---|---|
| Java unit + integration tests (Testcontainers MySQL, Redis, RabbitMQ) | `mvn -B verify` | Auth 23, Booking 31, Renter 18, Gateway 5: all pass |
| Notification tests (incl. RabbitMQ + Redis containers) | `cd Notification_Service && npm test` | 35 pass |
| Concurrency scenarios A–E (last room, duplicate callbacks, cancel races, expiry vs payment, idempotent retry) | `Booking_Service` `ConcurrencyTest` | pass |
| Full-stack smoke through the gateway | `scripts/smoke-test.sh` | 18/18 |
| Failure injection (RabbitMQ, Notification, Renter, Redis down) | `scripts/failure-injection.sh` | 16/16, nothing lost or dead-lettered |
| Resilience (MySQL restart, SIGKILL, duplicate/poison events, 2 Renter instances) | `scripts/resilience-test.sh` | 23/23 |
| Line coverage | JaCoCo / jest | Auth 80 %, Booking 84 %, Renter 89 %, Gateway 95 %, Notification 93 % |
| Search load, 1k hotels / 100k bookings | k6, [BENCHMARK.md](BENCHMARK.md) | 82.5 req/s, p95 401 ms (was 1.6 req/s, p95 14 s before the query fix) |
| Contention: 200 attempts for 10 free rooms | k6 | exactly 10 bookings, inventory 10/10 |

CI ([.github/workflows/ci.yml](.github/workflows/ci.yml)) runs three things:

- the Java and Node test suites
- a runtime dependency audit
- an image build followed by the smoke and failure-injection scripts against the whole stack

## Repository map

```
Auth_Service/ Booking_Service/ Renter_Service/ Api_Gateway/   Spring Boot 4 / Java 21 services
platform-common/       outbox + relay, processed-event guard, event topology, error model, JWT and security helpers
Notification_Service/  Node 22 / Express consumer and internal API
infra/                 MySQL init, RabbitMQ topology, Prometheus + alerts, Grafana, OTel collector
scripts/               generate-dev-env, smoke test, failure injection, resilience, observability check
bench/                 dataset generator and k6 scripts
docs/                  ADRs, diagrams, runbooks, interview guide
AUDIT.md PROGRESS.md BENCHMARK.md FINAL_REPORT.md   findings, history, measurements, final review
ACCEPTANCE_MATRIX.md FEATURE_PARITY.md             requirement-by-requirement evidence; comparison with the original code
```

## Invariants

The rules the code and tests protect are listed in [CLAUDE.md](CLAUDE.md#invariants-that-must-never-break). Examples:

- inventory never goes below 0 or above the total
- a booking reserves all of its nights or none
- a payment is confirmed once
- a wallet never goes negative, and every balance change has exactly one ledger row
- each booking gets at most one payout line
- no service reads another service's database
