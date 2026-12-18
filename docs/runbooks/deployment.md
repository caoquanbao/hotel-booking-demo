# From the demo stack to a real deployment

The compose stack is a demo: one host, the `dev` profile, generated secrets. It is **not** a production deployment.
What has to change:

| Area | Demo stack | Real deployment |
|---|---|---|
| Profile | `dev` (mock payments, simulated payouts, mock bank check, demo seed, ephemeral JWT key) | `prod`; `ProductionSafetyGuard` refuses to start with any mock/simulated mode or a missing key |
| Secrets | `.env` generated locally | secret manager; rotate `JWT_PRIVATE_KEY_PEM`, `OTP_SECRET`, client secrets, `KYC_ENCRYPTION_KEY` (key rotation needs a re-encryption job, not implemented) |
| JWT keys | generated at every Auth start (tokens die on restart) | fixed RS256 key pair, JWKS with overlap during rotation |
| MySQL | one container, three schemas, a user per service | managed MySQL (backups, PITR, replicas); one instance per service if isolation requires it |
| RabbitMQ / Redis | single nodes, one shared app user | clustered/managed; a user per service with per-queue permissions; Redis with persistence + auth/TLS |
| TLS | none (plain HTTP on 8000) | TLS terminated at a load balancer in front of the gateway |
| Payments | mock gateway | real MoMo/VNPay credentials, IPN URL reachable by the provider, reconciliation |
| Payouts / KYC | simulated transfer, mock bank | `PAYOUT_TRANSFER_MODE=MANUAL` (admin records the bank reference), `KYC_BANK_VERIFICATION_MODE=MANUAL` until a real bank API exists |
| E-mail / Telegram | dry-run | real provider credentials, SPF/DKIM |
| Observability | local Prometheus/Grafana/Jaeger | retention, Alertmanager routing, log shipping |
| Images | built locally from the verified jars | built in CI, scanned, pushed to a registry, deployed by digest |

Rollout notes: Flyway migrations run at service start, so deploy schema changes backwards-compatibly (expand, then
contract). Services shut down gracefully (`server.shutdown=graceful`); the outbox makes a crash between commit and
publish safe.
