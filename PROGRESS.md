# PROGRESS

Last updated: 2026-12-18. Branch `refactor/production-grade` (backup push target `claude/project-thread-joovo2`, approved by owner).

## Milestone status

| Milestone | Status | Commit | Notes |
|-----------|--------|--------|-------|
| M0 Audit & baseline | done | M0 commit | AUDIT.md §5 holds the baseline |
| M1 Structure & data ownership | next | — | |
| M2 Auth hardening | not started | — | |
| M3 Booking correctness | not started | — | |
| M4 Renter / wallet / ads / payout | not started | — | |
| M5 Messaging & Notification | not started | — | |
| M6 API Gateway | not started | — | |
| M7 Docker / CI / observability | not started | — | |
| M8 Tests & benchmark | not started | — | |
| M9 Docs | not started | — | |
| M10 Final review | not started | — | |

## M0 — what was done

* Read every Java/JS source, POM, package.json, config, schema and seed file.
* Built all three Maven projects, ran all tests, started all services against a disposable MySQL 8.4 container
  (results in AUDIT.md §5). Confirmed the shared-schema conflict and the broken partner-inventory mapping at runtime.
* Created AUDIT.md (52 verified findings: 11 P0), ROADMAP.md, ARCHITECTURE.md, BENCHMARK.md (method only), CLAUDE.md, ADR-0001, ADR-0002.

## Decisions (business ambiguities resolved conservatively)

* Booking statuses: keep existing `PENDING_PAYMENT, CONFIRMED, CANCELLED, COMPLETED`; add `EXPIRED`, `PAYMENT_FAILED`.
  Legacy `PAID` rows are migrated to `CONFIRMED` (code already treated them as equivalent).
* A stay becomes `COMPLETED` automatically once its check-out date has passed while `CONFIRMED` (nothing set it before; payout depends on it).
* Payment failure/cancellation releases the rooms and ends the booking in `PAYMENT_FAILED` (master task 2.3).
* Payment that succeeds after the booking expired/was cancelled is recorded and flagged `REFUND_PENDING`; the booking is not revived.
* Campaign `dailyBudget` is treated as the campaign's funded budget (current behaviour: never reset). Daily reset is not invented; listed as open question.
* Commission: Booking's pricing rule (rate × base price before discounts, `pricing.commission-rate`) is kept as the single source; payout uses the snapshot stored on the booking.

## Open questions for the owner

* Should `dailyBudget` reset every day (true "daily" budget) or is it a one-off prepaid budget?
* Refund policy for cancelling a `CONFIRMED` booking (full refund assumed in the mock flow).

## Known blockers

* None yet. (Real MoMo/VNPay integration is out of scope without credentials and a contract.)

## Next step

M1: create Maven parent + `platform-common`, rename packages, remove dead code, split databases, introduce Flyway.
