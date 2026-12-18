# Architecture Decision Records

Format: Context · Problem · Considered alternatives · Decision · Trade-offs · Consequences.

| ADR | Title | Status |
|-----|-------|--------|
| [0001](0001-database-per-service.md) | Database per service, events for cross-service data | Accepted |
| [0002](0002-module-structure.md) | Maven multi-module with a thin `platform-common` | Accepted |
| [0003](0003-inventory-and-booking-state.md) | Authoritative inventory and booking state machine | Accepted |
| [0004](0004-payments.md) | Payment confirmation: signed callbacks, state machine, simulator | Accepted |

Further ADRs are added as milestones land (inventory concurrency, booking state machine, payment idempotency,
outbox, RabbitMQ semantics, saga decision, wallet source of truth, JWT strategy, gateway, caching, ranking,
testing, observability).
