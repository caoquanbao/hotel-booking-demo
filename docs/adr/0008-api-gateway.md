# ADR-0008 — Spring Cloud Gateway as the single public entry point

**Status:** Accepted (M6)

## Context
Every service port was published directly; there was no common place for CORS, security headers, coarse rate limits
or correlation ids, and the services had to trust `X-Forwarded-For` from anywhere (AUDIT SEC-20).

## Decision
* `Api_Gateway` (Spring Cloud Gateway 5, WebFlux, port 8000) is the only published port in compose. Routes:
  Auth (`/api/auth/**`, `/api/users/**`, `/.well-known/jwks.json`, `/oauth2/**`), Booking (`/api/customer/**`,
  `/api/payments/**`, `/api/mock-payments/**`, `/api/v1/partners/**`), Renter (`/ads/**`, `/renter/**`,
  `/api/admin/payouts/**`, `/api/admin/renter-verifications/**`). Notification and all service actuators are not routed.
* **Edge JWT check:** a bearer token, when present, must verify against Auth's JWKS (issuer, audience
  `hotel-booking-api` or `hotel-booking-internal`, expiry), otherwise 401 before any service is called. Paths that are
  never public require a token. Roles and ownership stay in the services, which validate the token again: the gateway
  is a filter, not the only line of defence.
* **Rate limits** (Redis token bucket, key = client address seen by the gateway): sensitive auth endpoints 1/s burst 10,
  search 10/s burst 20, public ads 10/s burst 20, everything else 20/s burst 40. Payment IPNs are never limited.
  These are coarse per-IP limits in front of Auth's own per-account/per-IP throttling.
* **Edge hygiene:** client-supplied `Forwarded`/`X-Forwarded-*`/`X-Real-IP` are dropped and replaced by the real peer
  address; a safe `X-Correlation-Id` is kept or generated and returned; CORS allows only configured origins; security
  headers (nosniff, frame DENY, no-referrer, CSP, HSTS); 1 MB request limit; connect/response timeouts; access log with
  path only (query strings can carry tokens). Gateway metrics live on a separate management port (8001).

## Alternatives considered
* *nginx / Traefik* — fine for routing, but JWT validation against JWKS and Redis rate limiting would need plugins or
  Lua; the team already runs Spring. Rejected for consistency.
* *No gateway, services published directly* — every service would need CORS, rate limits and edge hardening, and the
  trust boundary for client IPs would be unclear. Rejected.

## Trade-offs / consequences
* One more hop (~1 ms locally) and one more component to operate. The gateway is stateless and can be scaled out;
  rate-limit state is in Redis.
* Redis unavailable → Spring's Redis rate limiter allows requests (fail-open), so an outage degrades protection, not
  availability. Auth keeps its own throttling.
* Behind a cloud load balancer, the peer address is the balancer: trusted-proxy handling must then be configured.
