# CLAUDE.md — working rules for this repository

Read this first, then `PROGRESS.md` (where work stands), `ROADMAP.md` (what remains), `AUDIT.md` (verified issues)
and `docs/adr/` (why things are the way they are).

## Working rules

* Work on branch `refactor/production-grade`. Never commit to `main`. Push only to the backup branch the owner
  approved (`claude/project-thread-joovo2`) — never merge, deploy or open PRs without the owner's go-ahead.
* Verify claims against the code before acting on them; do not trust older audits blindly.
* Do not drop or simplify existing business features to make an implementation easier. Do not change business rules
  silently — if a rule is ambiguous, pick the conservative reading and record it in PROGRESS.md "Decisions".
* Correctness and security before performance. No tech added for CV value.
* Never fabricate build, test, coverage or benchmark results. Never weaken a test to hide a bug.
* No secrets in the repo. Configuration comes from environment variables; `.env.example` holds placeholders only.
* Never send real e-mail/Telegram or real payments in tests (providers default to dry-run; mock gateway only in `dev`/`test`).
* One commit per verified milestone, message prefix `M<n>:`. Update PROGRESS.md in the same commit.

## Layout (target, see ARCHITECTURE.md)

```
pom.xml                  Maven aggregator/parent (Spring Boot 4.0.x, Java 21)
platform-common/         shared infrastructure only: event envelope, outbox relay, processed-event guard,
                         correlation id, error model, security helpers. No business logic.
Auth_Service/            com.hotelbooking.auth     port 8080  db auth_db
Booking_Service/         com.hotelbooking.booking  port 8081  db booking_db
Renter_Service/          com.hotelbooking.renter   port 8082  db renter_db
Api_Gateway/             com.hotelbooking.gateway  port 8000
Notification_Service/    Node 22 / Express         port 3004  Redis only
infra/                   compose support files: mysql init, prometheus, grafana, otel-collector
docs/adr/                Architecture Decision Records
```

## Build & test

```bash
mvn -B verify                       # all Java modules; integration tests use Testcontainers (needs Docker)
mvn -B -pl Booking_Service -am test # one module
(cd Notification_Service && npm ci && npm test)
./scripts/generate-dev-env.sh       # once: .env with random local secrets
mvn -B -DskipTests package && docker compose up -d --build --wait   # full stack, only :8000 published
./scripts/smoke-test.sh             # 18 end-to-end checks through the gateway (docs/runbooks/local-stack.md)
```

In the Claude cloud container Docker is available but the daemon must be started manually: `dockerd > /tmp/dockerd.log 2>&1 &`.

## Invariants that must never break

1. `room_inventory.reserved_rooms` is between 0 and `total_rooms` for every row (DB CHECK + conditional UPDATE).
2. A booking reserves **all** nights or none (`updated rows == nights`, otherwise rollback).
3. Inventory for a booking is released at most once (released only by a conditional state transition out of a holding state).
4. A payment order is confirmed at most once; duplicate callbacks are no-ops. The booking amount must equal the paid amount.
5. Business state and its outbox event are written in the same local transaction; delivery is at-least-once, consumers are idempotent (processed_events).
6. A failing downstream (Notification, Renter) never rolls back a committed payment or booking.
7. Wallet balance never goes negative; every balance change has exactly one ledger row with a unique reference.
8. One payout line per booking (unique constraint); only `COMPLETED` bookings older than the payout delay are paid.
9. Commission is computed once (Booking pricing, snapshotted on the booking) and reused by payout.
10. No service reads another service's database.
11. Mock payment endpoints exist only in `dev`/`test` profiles; the app refuses to start with mock payments under `prod`.
12. Never log tokens, Authorization headers, OTPs, passwords, reset tokens, or full KYC numbers.
