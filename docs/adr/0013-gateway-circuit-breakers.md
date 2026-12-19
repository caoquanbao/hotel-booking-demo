# ADR-0013 — Resilience4j circuit breakers at the gateway only

**Status:** Accepted (M14)

## Context
The master task lists Resilience4j. It should only be used where a synchronous call can fail. After M5 the services
talk to each other asynchronously (outbox + RabbitMQ, ADR-0007). The only remaining synchronous hops are:
client → gateway → service (HTTP), the services' JWKS fetch from Auth (cached keys, refreshed on unknown `kid`), and
Notification → SMTP/Telegram (Node, already retried through a delayed queue). Payment providers are not called
synchronously (redirect + IPN).

## Decision
* One circuit breaker per upstream service (`auth`, `booking`, `renter`) on every gateway route, via Spring Cloud
  CircuitBreaker + Resilience4j (`spring-cloud-starter-circuitbreaker-reactor-resilience4j`, version from the Spring
  Cloud 2025.1.1 BOM). `CircuitBreakerConfig` sets: count-based window of 20 calls, at least 10 calls, opens at 50 %
  failures, stays open 10 s, 3 trial calls when half-open (all configurable under `gateway.circuit-breaker.*`).
* Only connection errors and timeouts count as failures. A 4xx/5xx answer means the service is up and is passed through.
* Time limiter 20 s, longer than the HTTP client response timeout (15 s), so it never cuts a slow but working call.
* Fallback `forward:/fallback/{service}` returns a JSON 503 (`SERVICE_UNAVAILABLE`, original path, correlation id,
  `Retry-After: 10`), the same shape as the services' errors.
* State is exported as `resilience4j_circuitbreaker_state` and alerted on (`CircuitBreakerOpen`). The actuator
  `circuitbreakers` endpoint is on the private management port.
* No breaker inside the services: there is no synchronous dependency worth one, and a breaker around the database would
  only hide outages that health checks and the outbox already handle.

## Evidence
* `GatewayCircuitBreakerTest`: real dead upstream → JSON 503, OPEN after the minimum calls, later calls short-circuited
  (`notPermittedCalls` grows), the other breakers stay CLOSED, the service comes back → one trial call → CLOSED.
* Live stack (2026-12-19): with Renter stopped, 12 auctions through the gateway → 503 in 7–37 ms, Prometheus shows
  `state="open"`; after Renter is back the breaker closes and requests return 200.

## Consequences
* During an outage clients get a fast, explicit 503 instead of waiting for the connect timeout, and the gateway holds no
  connections for a dead service.
* A non-idempotent POST that timed out may still have been executed by the service; clients retry with an
  Idempotency-Key (bookings) as before.
