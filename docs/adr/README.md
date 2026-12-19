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
| [0010](0010-jwt-and-service-authentication.md) | RS256 JWT with JWKS, refresh rotation, client-credentials service tokens | Accepted |
| [0011](0011-refund-policy.md) | Configurable refund policy with an audit table in Booking | Accepted |
| [0012](0012-campaign-daily-budget.md) | Campaign daily budget as one row per business day | Accepted |
| [0013](0013-gateway-circuit-breakers.md) | Resilience4j circuit breakers at the gateway only | Accepted |

Topics without their own ADR are covered inside the ones above: inventory concurrency and the booking state machine
(0003), payment idempotency (0004), outbox, RabbitMQ semantics and the choreography decision (0007), wallet source of
truth (0005), JWT strategy (0010), observability and testing in CI (0009). No cache layer was added: no measured
need (BENCHMARK.md).
