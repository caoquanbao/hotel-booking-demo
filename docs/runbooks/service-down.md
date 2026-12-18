# Service down / high error rate

**Alerts:** `ServiceDown` (Prometheus cannot scrape a service for 2 minutes), `HighServerErrorRate` (> 5 % 5xx).

1. `docker compose ps` — is the container restarting or unhealthy?
2. `docker compose logs --tail 200 <service>` — look for the first `ERROR`. Typical causes:
   * `Access denied for user` — wrong `*_DB_PASSWORD`, or the MySQL volume was initialised with other passwords
     (the init script runs only on an empty volume). Fix `.env` or reset the volume.
   * Flyway validation failure — a migration was edited after it ran. Never edit an applied migration; add a new one.
   * `ProductionSafetyGuard` refusing to start — a `prod` profile with mock payments, simulated payouts, mock bank
     verification or a missing key. This is intended; fix the configuration.
   * JWKS unreachable — Booking/Renter/Gateway reject tokens until Auth is healthy.
3. Dependencies: `docker compose ps mysql redis rabbitmq`. Redis down: login rate limiting and the gateway rate limiter
   fail; RabbitMQ down: outbox rows accumulate (see [outbox-backlog.md](outbox-backlog.md)) but bookings and payments
   still commit.
4. A failed downstream never rolls back a committed booking or payment (invariant 6), so restarting a service is safe.
