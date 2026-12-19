# Pull request text (prepared, not opened)

Proposed title: **Production-grade refactor: database per service, outbox messaging, gateway, correctness and security fixes**

Base `main` ← head `refactor/production-grade` (also pushed as `claude/project-thread-joovo2`). 18 commits: one per
milestone (M0–M16), plus one M16 follow-up for a CI-only check fix. This is too large to review line by line. Review it milestone by milestone, using the commit
messages and PROGRESS.md.

---

## Summary

This refactors the hotel booking demo from four services sharing one database into a tested microservices backend.
All original business features are kept (see FEATURE_PARITY.md for the endpoint-by-endpoint comparison). The main
changes:

- **Security**:
  - payment confirmation only through signed provider callbacks
  - mock payments limited to dev/test
  - RS256/JWKS authentication on every service, with service tokens
  - server-side ad pricing
  - persisted OTP/password lockouts
  - refresh-token rotation with reuse detection
  - redacted logs and encrypted KYC
- **Correctness**:
  - atomic multi-night inventory reservation
  - booking state machine with expiry and completion jobs
  - once-only payment confirmation
  - ledgered campaign wallet with a daily budget per business day
  - configurable refund policy with an audit table
  - one payout line per booking
- **Architecture**:
  - database per service with Flyway
  - transactional outbox → RabbitMQ (DLQs, retry queue) → idempotent consumers
  - Spring Cloud Gateway with Redis rate limits and Resilience4j circuit breakers
- **Operations**:
  - Dockerfiles and a compose stack with healthchecks
  - Prometheus / Grafana / OTel Collector / Jaeger
  - runbooks, plus backup and restore
  - GitHub Actions that run unit and integration tests, static checks, and the full stack: smoke, failure injection,
    crash/restart resilience and an observability check

## Breaking changes

- New database layout (three schemas, a user per service). There is no automated migration of existing data from the old
  shared schema; a plan is in `docs/runbooks/legacy-data-migration.md`.
- `POST /api/mock-payments/{gw}/{orderId}/callback` is replaced by `…/complete` (dev/test only). Real confirmations
  arrive only at `/api/payments/vnpay/ipn`, `/api/payments/momo/ipn` or `/api/payments/callback`.
- `POST /internal/renter/booking-notification` is removed and replaced by RabbitMQ events.
- Partner inventory sync is served by Booking, at the same path through the gateway.
- `POST /ads/click` takes an impression token; the client no longer sends a price.
- Clients call the gateway on :8000. The services are no longer published.

## How it was tested

| Check | Result |
|---|---|
| `mvn -B clean verify` (Testcontainers MySQL, Redis, RabbitMQ) | 102 tests, 0 failures (platform-common 3, Auth 24, Booking 47, Renter 22, Gateway 6) |
| `npm test` / `npm run lint` / `npm audit --omit=dev` | 37 passed / 0 problems / 0 vulnerabilities |
| `scripts/smoke-test.sh` | 18/18 |
| `scripts/failure-injection.sh` | 16/16 |
| `scripts/resilience-test.sh` | 23/23 |
| `scripts/observability-check.sh` | 13/13 |
| k6 on 10k hotels / 100k room types / 1M bookings | BENCHMARK.md §3 (0 errors; auction 63.9 → 236.3 req/s, search 8.0 → 17.8 req/s) |

ACCEPTANCE_MATRIX.md lists every requirement with its evidence. It also lists what is PARTIAL, BLOCKED or MISSING.

## Known limitations

This is not production-ready. FINAL_REPORT.md §5–6 has the full list. The main gaps:

- payments are mocked, and there is no reconciliation
- refunds and payout transfers are manual
- Google login and the RabbitMQ trace hop are untested
- infrastructure is single-node with no TLS
- there is no key rotation

## Reviewer checklist

- [ ] Read CLAUDE.md (invariants) and ACCEPTANCE_MATRIX.md §4 (what is not verified)
- [ ] Check the breaking changes above against any client in use
- [ ] Rotate nothing: no real credential was found in history (gitleaks; reviewed false positives in `.gitleaksignore`)
- [ ] CI green on the head commit

🤖 Generated with [Claude Code](https://claude.com/claude-code)

https://claude.ai/code/session_01FW69TJwaf3nE8pYmjGbChj
