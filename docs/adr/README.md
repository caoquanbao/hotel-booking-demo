# Architecture Decision Records

Format: Context · Problem · Considered alternatives · Decision · Trade-offs · Consequences.

| ADR | Title | Status |
|-----|-------|--------|
| [0001](0001-database-per-service.md) | Database per service, events for cross-service data | Accepted |
| [0002](0002-module-structure.md) | Maven multi-module with a thin `platform-common` | Accepted |
| [0003](0003-inventory-and-booking-state.md) | Authoritative inventory and booking state machine | Accepted |
| [0004](0004-payments.md) | Payment confirmation: signed callbacks, state machine, simulator | Accepted |
| [0005](0005-ads-wallet-and-auction.md) | Ads: database wallet with ledger, server-side GSP auction, single-use impressions | Accepted |
| [0006](0006-payouts-and-partner-verification.md) | Partner payouts from a booking read model; encrypted partner verification | Accepted |
| [0007](0007-messaging-outbox-and-idempotent-consumers.md) | Messaging: transactional outbox, RabbitMQ topology, idempotent consumers, choreography | Accepted |
| [0008](0008-api-gateway.md) | Spring Cloud Gateway as the single public entry point | Accepted |
| [0009](0009-containers-ci-and-observability.md) | Containers, compose topology, CI and observability | Accepted |

Further ADRs are added as milestones land (inventory concurrency, booking state machine, payment idempotency,
outbox, RabbitMQ semantics, saga decision, wallet source of truth, JWT strategy, gateway, caching, ranking,
testing, observability).
