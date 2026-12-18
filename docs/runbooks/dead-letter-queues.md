# Dead-letter queues

**Alert:** `DeadLetterQueueNotEmpty`.

Every consumer queue `<q>` has a dead-letter queue `<q>.dlq` (exchange `hotel.events.dlx`). A message lands there after
the bounded retry (Java: 5 attempts with backoff; Notification: `RABBITMQ_MAX_DELIVERIES` with a delayed retry queue)
or immediately when it cannot be parsed.

## 1. Look before acting

```bash
docker compose exec rabbitmq rabbitmqctl list_queues name messages | grep dlq
docker compose logs renter booking notification --since 1h | grep -iE "exhausted|dead|invalid"
```

Read a message without removing it (management API; `ackmode` requeues it):

```bash
set -a; . ./.env; set +a
docker compose run --rm -T --no-deps --entrypoint curl rabbitmq-init -fsS -u "$RABBITMQ_USERNAME:$RABBITMQ_PASSWORD" \
  -H 'content-type: application/json' -X POST http://rabbitmq:15672/api/queues/%2F/renter.booking-events.dlq/get \
  -d '{"count":5,"ackmode":"ack_requeue_true","encoding":"auto"}'
```

Notification payloads may contain e-mail addresses: do not paste them into tickets.

## 2. Decide

* **Bug in the consumer** (exception in the logs for a valid event): fix and deploy first, then replay.
* **Transient dependency failure** (database or provider down): replay once the dependency is healthy.
* **Poison message** (not valid JSON / unknown schema): it will fail again. Record it, then purge.

## 3. Replay (move the DLQ back to its queue)

Consumers are idempotent, so replaying messages that were already partly processed is safe.

```bash
docker compose exec rabbitmq rabbitmq-plugins enable --quiet rabbitmq_shovel
docker compose exec rabbitmq rabbitmqctl set_parameter shovel dlq-replay \
  '{"src-protocol":"amqp091","src-uri":"amqp://","src-queue":"renter.booking-events.dlq","src-delete-after":"queue-length",
    "dest-protocol":"amqp091","dest-uri":"amqp://","dest-queue":"renter.booking-events"}'
docker compose exec rabbitmq rabbitmqctl list_queues name messages | grep booking-events
```

The shovel moves the messages present when it started and then deletes itself. Verified on the compose stack: a poison
message moved back, was retried by Renter and returned to the DLQ, and the shovel removed itself.

## 4. Purge (only after recording what is dropped)

```bash
docker compose exec rabbitmq rabbitmqctl purge_queue renter.booking-events.dlq
```
