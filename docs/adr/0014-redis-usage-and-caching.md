# ADR-0014 — Redis for short-lived coordination, no read cache

**Status:** Accepted (written in M15; it records decisions made in M2–M8)

## Context
The master task asks for Redis "for cache, rate limiting, idempotency and suitable use cases". The original code used
Redis as the campaign wallet balance and deducted money there before the database commit (AUDIT FIN-01). Redis is a
single node in the demo stack, and its contents can be lost on a restart.

## Problem
Which data may live in Redis without a second source of truth, and is a read cache justified by measurements?

## Considered alternatives
* **Redis as a read cache for search / hotel details** with TTL plus invalidation by events.
* **Redis counters for inventory or wallet** (Lua scripts), with MySQL synchronised asynchronously.
* **Redis only for short-lived, rebuildable coordination data** (chosen).

## Decision
Redis holds only data whose loss is safe or self-healing:

| Use | Key | TTL | When Redis is down |
|---|---|---|---|
| Gateway rate limits (token bucket) | Spring Cloud Gateway `request_rate_limiter.*` | bucket lifetime | fail-open: requests pass, so protection degrades but service continues (ADR-0008) |
| Auth rate limits (login per e-mail, OTP challenges, verify attempts) | `RateLimiter` keys | window | per-instance in-memory window; lockout counters are in MySQL anyway |
| Google sign-in one-time code | `auth:oauth2:code:<sha256>` | 60 s | Google login unavailable; password login unaffected |
| Notification de-duplication | `SET NX PX` on the producer's idempotency key | 7 days | messages stay in RabbitMQ and are retried until Redis is back (failure injection F4) |

There is **no read cache**. Money, inventory and booking state live only in MySQL.

## Trade-offs
* Measurements did not show a need for a cache. At 10k hotels, search costs about 1.1 s per request. That time is
  spent aggregating inventory per city (BENCHMARK.md §3), and a TTL cache keyed by (city, dates, filters) would rarely
  hit for date-specific availability. Caching availability would also risk showing rooms that are already sold. The
  bounded fix (a precomputed availability read model) is listed as a follow-up.
* Without a cache, MySQL carries all the read load. This is acceptable at the measured throughput, and the decision
  should be revisited with production traffic patterns.
* Cache stampede, cache penetration and invalidation do not apply, because nothing is cached. If a cache is added later,
  it should be keyed per hotel, invalidated by `catalog.hotel.*` events and never used for availability.

## Consequences
* Losing Redis loses no business data (failure injection F4: login, search, booking and payment keep working).
* Redis-backed behaviour has its own tests: `loginIsRateLimitedPerEmail`, `sensitiveAuthEndpointsAreRateLimitedPerClient`,
  and Node `rabbitmq-redis.integration.test.js` (one send across two consumer instances).
