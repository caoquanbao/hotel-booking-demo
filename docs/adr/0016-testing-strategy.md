# ADR-0016 — Testing strategy: real infrastructure for invariants, scripts for the running stack

**Status:** Accepted (written in M15; applied since M2)

## Context
At the baseline there were 6 Java tests (context loads that needed a local MySQL, 2 ranking unit tests) and 5 Node tests.
The invariants that matter (no overselling, confirm once, wallet never negative, one payout per booking) are properties
of SQL statements, transactions and message delivery. Mocks cannot show them.

## Problem
Which kind of test should prove which property, so that a green build means something?

## Considered alternatives
* Mostly unit tests with mocked repositories: fast, but they cannot catch a wrong `WHERE` clause, a missing constraint
  or a deadlock.
* An embedded H2 database: a different SQL dialect and different locking (no `SKIP LOCKED` semantics, no MySQL CHECK
  behaviour).
* **Layered** (chosen).

## Decision
| Layer | Tool | Proves |
|---|---|---|
| Unit | JUnit 5 / Mockito, Jest | pure rules: pricing, refund tiers, GSP price, document validators, OTP format, signatures against independent implementations, outbox backoff |
| Integration | Spring Boot tests + Testcontainers (MySQL 8.4, Redis 7, RabbitMQ 3.13) over real HTTP | Flyway on an empty schema, SQL and locking, security rules, ownership, events through RabbitMQ, DLQ |
| Concurrency | the same containers, thread pools with a start latch | scenarios A–E from the master task, 1,000 vs 10 rooms, 100 duplicate callbacks, concurrent clicks, refunds and payout runs |
| Stack | `scripts/smoke-test.sh` (18), `failure-injection.sh` (16), `resilience-test.sh` (23) against `docker compose` | gateway routing, outages, SIGKILL restarts, poison messages, two Renter instances |
| Load | k6 (`bench/`) | throughput and latency, with dataset and machine recorded (BENCHMARK.md) |
| Static | ESLint, shellcheck, promtool, gitleaks, `npm audit`, JaCoCo reports | hygiene; coverage is reported, not used as a target |

Rules: a test that finds a bug is never weakened, and the fix gets a regression test. Rate-limit buckets are separated
per test with `X-Forwarded-For`. E-mails and OTPs are read from `outbox_events`, so nothing is ever sent.

## Trade-offs
* Container start-up makes `mvn verify` take several minutes. CI runs all layers except load on every push.
* Stack scripts need Docker and take minutes; they run in the CI `compose-smoke` job, not on every local build.
* Branch coverage is about 60 % in Auth and Booking. The uncovered branches are mostly error mapping and defensive checks.

## Consequences
The test names in ACCEPTANCE_MATRIX.md are the evidence for each requirement. A requirement without such a test is
marked IMPLEMENTED_NOT_VERIFIED, not VERIFIED.
