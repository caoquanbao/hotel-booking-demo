# Outbox backlog

**Alerts:** `OutboxBacklogGrowing` (> 100 unpublished events for 10 minutes), `OutboxPublishFailures`.

Each service writes its events to `outbox_events` in the same transaction as the business change; a relay publishes
them to the `hotel.events` exchange with publisher confirms and marks a row sent only after the broker confirms.

1. Is RabbitMQ healthy? `docker compose ps rabbitmq`, `docker compose logs rabbitmq --tail 100`.
2. Relay errors: `docker compose logs <service> | grep -i outbox`.
3. Oldest pending rows (read only):
   ```sql
   SELECT id, event_type, status, attempts, next_attempt_at, last_error, created_at FROM outbox_events
   WHERE published_at IS NULL ORDER BY created_at LIMIT 20;
   ```
4. "Unroutable" warnings mean no queue is bound for that routing key. The topology is pre-declared by
   `rabbitmq-init` (`infra/rabbitmq/definitions.json`); re-run it with `docker compose up rabbitmq-init` after a broker
   reset. A new consumer queue must be added to `definitions.json` as well as to the consumer code.
5. Once the broker is back the relay drains the backlog by itself. Consumers are idempotent (`processed_events` /
   Redis keys), so the at-least-once redelivery this can cause is harmless.

Do not delete outbox rows to "clear" the alert: that drops events other services need (bookings would never reach
Renter's payout read model).

## Events that keep failing (`outbox.publish.stuck`)

Rows are never given up on: they stay `PENDING` and are retried at most every `platform.outbox.max-backoff` (5 min).
From `platform.outbox.max-attempts` (20) on, each failure logs `still unpublished after N attempts` at ERROR and
increments `outbox_publish_stuck_total`. Usual cause: RabbitMQ unreachable or credentials changed. Fix the broker
connection; the rows drain by themselves. To retry immediately after the fix:
`UPDATE outbox_events SET next_attempt_at = NOW(3) WHERE status = 'PENDING';`
