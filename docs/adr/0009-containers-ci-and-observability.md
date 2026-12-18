# ADR-0009 — Containers, compose topology, CI and observability

**Status:** Accepted (M7)

## Context
The old `docker-compose.yml` started only MySQL, RabbitMQ and Redis with published ports and hard-coded passwords; the
services had no images, there was no CI, and nothing collected metrics or traces. Events published before a consumer
queue existed were dropped as unroutable (the outbox relay only logs them).

## Decision
* **Images package the jar Maven verified.** Each Java Dockerfile is multi-stage: a stage extracts Spring Boot layers
  from `target/<service>.jar`, the runtime stage (`eclipse-temurin:21-jre-alpine`) runs as a non-root user. CI builds
  the images from the jars of the job whose tests passed, so the image is the tested artifact and Maven runs once.
  Trade-off: `docker compose up --build` needs `mvn package` first (documented). Notification is a two-stage Node 22
  image with production dependencies only, running as `node`.
* **Compose:** one MySQL with a database and a least-privilege user per service (init script reads passwords from the
  environment), Redis with a password, RabbitMQ, the five services and the gateway. Only the gateway port is published;
  observability UIs bind to 127.0.0.1. All secrets come from `.env` (`${VAR:?}` makes missing values fail fast);
  `scripts/generate-dev-env.sh` creates a random one. Healthchecks use the actuator readiness probes, and start order
  follows them.
* **Topology pre-declared:** a one-shot `rabbitmq-init` container imports `infra/rabbitmq/definitions.json`
  (exchanges, every consumer queue with its DLQ, bindings, the notification retry queue) through the management API
  before any service starts. Queue arguments match `EventTopology` and the Node consumer exactly. Importing at broker
  boot was rejected: a boot-time definitions file replaces the default user, and user credentials must not live in a
  file in the repository.
* **Observability profile** (`docker compose --profile observability up`): Prometheus scrapes `/actuator/prometheus`
  of each Java service, the gateway's management port and RabbitMQ (aggregate + per-queue); alert rules cover service
  down, 5xx rate, outbox backlog/failures, non-empty DLQs and inventory release mismatches, each linking a runbook.
  Grafana is provisioned with Prometheus and Jaeger data sources and an overview dashboard. Services export OTLP traces
  to an OpenTelemetry collector that forwards to Jaeger, so the tracing backend can change without touching services.
  OTLP metric push is disabled (metrics are pulled); trace export is off unless `TRACING_EXPORT_ENABLED=true`.
* **CI (GitHub Actions):** `mvn -B verify` (unit + Testcontainers), Notification `npm test` and a runtime dependency
  audit, then a job that builds all images, starts the stack with generated secrets and runs `scripts/smoke-test.sh`
  through the gateway.

## Alternatives considered
* *Compile inside Docker* — self-contained, but builds twice in CI and needs repository access from inside the build;
  rejected for this project.
* *Loki/ELK for logs* — logs are structured JSON with correlation ids on stdout; a log store is environment specific
  and not added (no tech for its own sake).
* *Kubernetes manifests* — out of scope by the project rules.

## Consequences
* The Notification service exposes no Prometheus metrics yet; it is observed through logs, health and queue depth.
* Alerts are evaluated but not routed (no Alertmanager).
* The demo runs the `dev` profile; [deployment.md](../runbooks/deployment.md) lists what changes for a real deployment.
