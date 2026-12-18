# ADR-0002 — Maven multi-module with a thin `platform-common`

## Context
Each Spring service was an independent Maven project with copy-pasted infrastructure: `NotificationClient` and
three notification DTOs (×3), JWT provider/filter (×2), ranking classes (×2, one copy unused). Packages were the
generated `com.example.demo`; Booking had two `@SpringBootApplication` classes.

## Considered alternatives
1. Keep separate projects, copy shared code. No coupling, but bugs get fixed in one copy only.
2. Shared library with domain models and business logic. Removes duplication but couples domains (a change to Booking's model forces Renter releases).
3. Parent POM + one small infrastructure module, domains stay in their services.

## Decision
Option 3. Root `pom.xml` is both aggregator and parent (Spring Boot parent, common plugin config: JaCoCo, Surefire/Failsafe).
`platform-common` contains only cross-cutting infrastructure: event envelope, transactional outbox + relay,
processed-event (inbox) guard, correlation-id filter, error response model, JWT resource-server helpers, scheduler lock.
No entity or rule of any business domain lives there. Ranking stays in Booking only (Renter copy deleted).
Packages become `com.hotelbooking.{auth,booking,renter,gateway,common}`.

## Trade-offs
* A change in `platform-common` rebuilds every service; kept small and versioned with the repo.
* Services must still be deployable independently: each produces its own image from the same build.

## Consequences
Dockerfiles build from the repository root (they need the parent POM and `platform-common`).
