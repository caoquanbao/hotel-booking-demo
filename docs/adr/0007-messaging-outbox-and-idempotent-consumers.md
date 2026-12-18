# ADR-0007 — Messaging: transactional outbox, RabbitMQ topology, idempotent consumers, choreography

**Status:** Accepted (M1–M5)

## Context
Cross-service effects (e-mails, owner notifications, payout data, reviewer profiles) used to be synchronous HTTP calls
inside database transactions; a Notification or Renter outage rolled back logins, password resets and even confirmed
payments (AUDIT BUS-03, ARC-03). RabbitMQ was used by one flow without DLQ or confirms (ARC-04).

## Decision
* **Transactional outbox** (platform-common): the business change and its event are written in one local transaction
  (`OutboxWriter`, propagation MANDATORY). `OutboxRelay` publishes pending rows with publisher confirms, exponential
  backoff on failure, and redacts `notification.requested` payloads (OTP codes, links) after publishing.
* **Topology:** one durable topic exchange `hotel.events`, routing key = event type; each consumer owns a durable queue
  with DLX `hotel.events.dlx` → `<queue>.dlq`. Java consumers: bounded listener retry (5 attempts, exponential),
  `default-requeue-rejected=false`, malformed envelopes rejected straight to the DLQ.
* **Idempotent consumers:** Java consumers record `(event_id, consumer)` in `processed_events` in the same transaction
  as their effect; read models are written with upserts that tolerate reordering (forward-only status, highest
  review count wins). The Notification service de-duplicates on the producer's `idempotencyKey` with Redis `SET NX`
  (PROCESSING 2 min, COMPLETED 7 days) and retries transient failures through a TTL retry queue before the DLQ.
* **Choreography, no saga orchestrator.** The only multi-step business flow (booking → payment → confirmation →
  completion → payout) is owned by Booking's state machine; other services react to its events and never need to
  compensate Booking. A saga framework would add a coordinator with nothing to coordinate.

## Trade-offs / consequences
* Delivery is at-least-once and eventually consistent (seconds). Consumers must stay idempotent; tests replay events.
* A message published before its consumer queue exists is unroutable (the relay logs it). Compose (M7) pre-declares
  queues through RabbitMQ definitions so start-up order does not matter.
* Outbox rows are kept for a retention period and then deleted by a nightly job; DLQ messages need an operator
  (runbook in M7).
