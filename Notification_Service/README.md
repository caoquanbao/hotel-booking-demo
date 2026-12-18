# Notification Service

Node 22 / Express service that delivers e-mail and Telegram notifications for the hotel booking system.

## How notifications arrive

1. **RabbitMQ (main path).** Auth, Booking and Renter write a `notification.requested` event into their transactional
   outbox; the relay publishes it to the `hotel.events` topic exchange. This service consumes the
   `notification.requests` queue (prefetch 10).
2. **Internal HTTP API** `POST /api/notifications/send` for operators/tools. Requires an Auth service token
   (client credentials, audience `hotel-booking-internal`, scope `notifications.send`), verified against Auth's JWKS.

## Delivery guarantees

* At-least-once delivery from the broker, **at-most-once sending per `metadata.idempotencyKey`**: the key is claimed
  with Redis `SET NX` (shared by all instances, survives restarts). `PROCESSING` keys expire after 2 min so a crashed
  worker cannot block a key; `COMPLETED` keys are kept 7 days.
* Invalid or malformed requests are rejected to `notification.requests.dlq` (never retried).
* Transient failures (SMTP/Telegram down, Redis down) are re-published to `notification.requests.retry` with a growing
  TTL (5 s, 10 s, 20 s, …) and dead-lettered after `RABBITMQ_MAX_DELIVERIES` attempts.
* Providers default to **dry-run** (`MAIL_ENABLED=false`, `TELEGRAM_ENABLED=false`): nothing is sent unless enabled.

## Security

* Templates HTML-escape every interpolated value; only `http(s)` links are rendered; subjects are single-line.
* Logs never contain payloads (OTP codes, links), bot tokens or full e-mail addresses (masked `j***@example.com`).
* Validation errors return field paths only.
* `HTTP_AUTH_ENABLED=false` and a missing `REDIS_URL` are refused when `NODE_ENV=production`.

## Endpoints

| Method | Path | Auth |
|--------|------|------|
| POST | `/api/notifications/send` | service token, scope `notifications.send` |
| GET | `/health`, `/health/live` | none |
| GET | `/health/ready` | none (RabbitMQ consumer + idempotency store) |

## Run and test

```bash
cp .env.example .env
npm ci
npm start
npm test                 # unit + HTTP + Testcontainers (RabbitMQ, Redis); needs Docker
SKIP_CONTAINER_TESTS=true npm test   # without Docker
```

Notification types: VERIFY_EMAIL, RESET_PASSWORD, LOGIN_OTP, BOOKING_CONFIRMATION, PAYMENT_SUCCESS, BOOKING_CANCELLED
(e-mail); PAYMENT_FAILED, SYSTEM_ERROR, RENTER_VERIFICATION_RESULT, INVENTORY_ABNORMAL (ops Telegram chat).
