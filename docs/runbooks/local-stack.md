# Local stack

## Start

```bash
./scripts/generate-dev-env.sh          # once: .env with random local secrets (gitignored)
mvn -B -DskipTests package             # the Java images package these jars
docker compose up -d --build --wait    # core stack; only the gateway is published (http://localhost:8000)
./scripts/smoke-test.sh                # 18 end-to-end checks through the gateway
```

Observability (Prometheus http://localhost:9090, Grafana http://localhost:3001, Jaeger http://localhost:16686, all bound
to 127.0.0.1): set `TRACING_EXPORT_ENABLED=true` in `.env`, then `docker compose --profile observability up -d`.

Behind a TLS-intercepting proxy the Notification image needs the proxy CA for `npm ci`:
`docker build --secret id=extra_ca,src=/path/ca.pem -t hotel-booking/notification-service:local Notification_Service`.

## Inspect

```bash
docker compose ps                                     # health of every container
docker compose logs -f booking                        # JSON logs; filter by correlationId
docker compose exec rabbitmq rabbitmqctl list_queues name messages consumers
docker compose exec mysql mysql -uroot -p booking_db  # root password is in .env
```

Every response carries `X-Correlation-Id`; the same id is in the logs of every service the request touched and in
the events it caused.

## Reset

`docker compose down -v` deletes all data (databases, queues, Redis). The MySQL init script and the RabbitMQ topology
import run again on the next start.

## Demo accounts (dev profile only)

Password: `DEV_SEED_PASSWORD` from `.env` (default `Demo@12345`). `normal@test.com`, `user2@test.com` (USER),
`otp@test.com` (USER, login OTP), `owner@test.com` (owns hotels 1, 2), `owner2@test.com` (owns hotel 3),
`admin@test.com` (ADMIN). Mock payment: `POST /api/mock-payments/{vnpay|momo}/{orderId}/complete?result=success`.
