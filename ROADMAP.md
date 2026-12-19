# ROADMAP

Source: the master task "HOTEL BOOKING SYSTEM: PRODUCTION-GRADE REFACTOR" (phases 0–11, 25 acceptance criteria).
This file lists the milestones in execution order, what each must deliver, and how it is verified.
Progress and evidence live in `PROGRESS.md`; findings in `AUDIT.md`; decisions in `docs/adr/`.

## Execution order and why it differs from the phase numbers

Phase 3 (data ownership + Flyway + module structure) is executed **before** Phase 1/2, and the remaining
work is then done **service by service** (schema + security + correctness + tests per service) instead of
phase by phase. Every security and
correctness fix touches the schema, the packages and the shared code; doing the structural move first avoids
writing every fix twice and lets the fixes be tested against the final schema with Testcontainers.
No requirement is dropped by the reordering.

| Milestone | Master phases | Deliverables | Verified by |
|-----------|---------------|--------------|-------------|
| **M0** Audit & baseline | 0 | AUDIT.md, ROADMAP.md, PROGRESS.md, CLAUDE.md, ARCHITECTURE.md, BENCHMARK.md, ADR index, baseline build/test record | Baseline section of AUDIT.md |
| **M1** Structure | 3.4 | Maven parent + `platform-common` (outbox, inbox, error model, correlation id, JWT helpers, DB lock); packages `com.hotelbooking.*`; dead code removed | `mvn install` green |
| **M2** Auth: data + hardening | 3.1, 3.2, 1.2–1.5 | `auth_db` + Flyway V1 (seed only in `dev`), entities validated by Hibernate; RS256 + JWKS; claims iss/aud/sub/roles/jti/tv; refresh rotation with reuse detection & row lock; logout of own session only; OTP sent only after password check, delivered through outbox, Redis-backed rate limit & failure counters that survive rollback; dev seed only in `dev`; no token/OTP logging; registration endpoint; password policy; client-credentials service tokens | Security regression tests per SEC-ID |
| **M3** Booking: data + correctness | 3.1, 3.2, 1.1, 1.6, 2.x, 4.1, 4.2 | `booking_db` + Flyway; resource-server auth; validated DTOs; state machine; atomic multi-night reservation; payment table + signed callbacks + idempotency; mock payment only in dev/test (startup guard); expiry & completion schedulers; transactional outbox; no HTTP in transactions | Integration + concurrency tests (scenarios A, B, C) |
| **M4** Renter: data, wallet, ads, payout | 3.1, 3.2, 1.2, 1.6, 5.x | `renter_db` + Flyway; Spring Security + ownership; wallet DB ledger as source of truth; server-side auction pricing (GSP in currency units) with impression tokens; click dedup & budget-safe deduction; payout from event read model with batch lock and lifecycle; partner inventory sync via events; KYC data masked in logs | Tests for scenarios D, E + financial invariants |
| **M5** Messaging & Notification | 4.3, 4.5, 1.2 | Topic exchange, per-consumer queues, retry with backoff, DLQ, processed-event tables, event envelope v1; Notification: service-token auth, AMQP consumer with manual ack, Redis idempotency, dependency upgrades, tests | Integration tests with RabbitMQ container; jest |
| **M6** API Gateway | 7, 3.3 | Spring Cloud Gateway: routing, JWT check, Redis rate limit, correlation id, CORS, size limits, timeouts, internal paths blocked; OpenAPI per service | Gateway integration tests + compose smoke |
| **M7** Docker, CI, observability | 9.x | Dockerfiles (multi-stage, non-root), compose with health checks & profiles, Prometheus, Grafana dashboards, OTel collector + Jaeger, structured logs, GitHub Actions | `docker compose up --build` smoke; CI config lint |
| **M8** Test depth & benchmark | 6.x, 8.x | Search optimisation (batch queries, pagination, indexes), dataset generator, k6 scripts, E2E script, failure-injection tests, JaCoCo/jest coverage | BENCHMARK.md with measured numbers |
| **M9** Docs & portfolio | 10.x | README, Mermaid diagrams, ADRs, INTERVIEW_GUIDE, demo script | Diagrams cross-checked with code |
| **M10** Independent review | 11.x | Full regression, FINAL_REPORT.md | FINAL_REPORT.md |
| **M11** Owner decisions (2026-12-19) | 5.3, 2.4 | Daily campaign budget per business day; configurable demo refund policy + refunds audit (ADR-0011/0012) | `DailyBudgetTest`, `RefundIntegrationTest` |
| **M12** Advanced tests | 8.4, 8.5 | 1,000 vs 10 rooms, multi-night, 100 callbacks; crash/restart/poison/2-instance script | `AdvancedConcurrencyTest`, `resilience-test.sh` |
| **M13** Large benchmark | 6.5, 6.6 | 10k hotels / 100k room types / 1M bookings; fixes found | BENCHMARK.md §3 |
| **M14** Architecture verification | 4.5, 9.x, 11 | Resilience4j at the gateway, Notification metrics, static checks in CI, review fixes | `GatewayCircuitBreakerTest`, CI |
| **M15** Acceptance evidence | 11, owner request | ACCEPTANCE_MATRIX.md, FEATURE_PARITY.md, missing docs, observability check, ARC-20 fix | `OutboxRelayLockingTest`, `observability-check.sh` |
| **M16** Final regression + delivery | 11.4, 11.5 | Fresh-stack regression, final docs, PR text (no PR) | FINAL_REPORT.md §1 |

## Acceptance criteria (from the master task, §12)

Each criterion and every phase requirement is tracked in `ACCEPTANCE_MATRIX.md` with status VERIFIED /
IMPLEMENTED_NOT_VERIFIED / PARTIAL / BLOCKED / MISSING and its evidence.

1. No verified, unhandled P0. 2. No negative room quantity. 3. No overselling under concurrency.
4. No partial reservation. 5. Expired booking releases inventory exactly once. 6. Payment callback authenticated
and idempotent. 7. Notification failure never loses a paid booking. 8. Wallet never negative. 9. No double deduction.
10. Ledger reconcilable. 11. No duplicate payout. 12. Clear DB ownership. 13. No cross-service DB access.
14. Flyway works. 15. Gateway works. 16. RabbitMQ retry + DLQ work. 17. Outbox + consumer idempotency tested.
18. AuthN/AuthZ on every service. 19. Compose starts the system (verified environment). 20. Valid CI.
21. Metrics and traces observable. 22. README/diagrams match code. 23. Real test & benchmark results.
24. No business feature lost. 25. Production-readiness limits stated.

## Out of scope (by instruction)

Kubernetes, Kafka, Spark, HDFS, Elasticsearch; real payment-gateway integration without credentials/contract;
real money transfer; building a frontend (none exists in the repo).
