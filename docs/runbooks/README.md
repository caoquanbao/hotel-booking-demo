# Runbooks

Operational procedures for the compose stack. Every alert in `infra/prometheus/alerts.yml` links to one of these.

| Runbook | When |
|---|---|
| [local-stack.md](local-stack.md) | Start, stop, reset and inspect the stack |
| [service-down.md](service-down.md) | `ServiceDown`, `HighServerErrorRate` |
| [outbox-backlog.md](outbox-backlog.md) | `OutboxBacklogGrowing`, `OutboxPublishFailures` |
| [dead-letter-queues.md](dead-letter-queues.md) | `DeadLetterQueueNotEmpty` |
| [inventory-mismatch.md](inventory-mismatch.md) | `InventoryReleaseMismatch` |
| [deployment.md](deployment.md) | What changes between the demo stack and a real deployment |

Alert routing (Alertmanager, paging) is environment specific and is not part of this repository.
