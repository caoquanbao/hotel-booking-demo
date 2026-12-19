#!/usr/bin/env bash
# Observability check against a running stack started with `--profile observability` and TRACING_EXPORT_ENABLED=true
# in .env. Proves that the telemetry is actually produced and collected, not only configured:
#   O1 Prometheus scrapes every target and has the alert rules loaded
#   O2 after one booking + payment, business / platform metrics exist: outbox, circuit breakers, Notification, HTTP, RabbitMQ, Hikari
#   O3 Grafana is healthy and the provisioned dashboard exists
#   O4 a request through the gateway produces one trace that spans the gateway and the booking service (Jaeger)
# Requires: curl, jq, docker compose, a .env next to docker-compose.yml.
set -euo pipefail
cd "$(dirname "$0")/.."
source scripts/lib/common.sh
set -a; . ./.env; set +a
PROM="${PROMETHEUS_URL:-http://127.0.0.1:9090}"
JAEGER="${JAEGER_URL:-http://127.0.0.1:16686}"
GRAFANA="${GRAFANA_URL:-http://127.0.0.1:3001}"
pass=0

prom() { curl -sf "$PROM/api/v1/query" --data-urlencode "query=$1" | jq -r '.data.result[0].value[1] // "0"'; }

echo "O1 Prometheus targets and rules"
curl -sf "$PROM/-/ready" >/dev/null || fail "Prometheus is not reachable at $PROM (start with --profile observability)"
all_up() {
  curl -sf "$PROM/api/v1/targets" \
    | jq -e '[.data.activeTargets[]] | length >= 7 and all(.health == "up")' >/dev/null
}
# a container restarted just before (e.g. by resilience-test.sh) stays "down" until its next scrape
wait_until 90 "all scrape targets up (see $PROM/targets)" all_up
targets=$(curl -sf "$PROM/api/v1/targets" | jq '[.data.activeTargets[]] | length')
ok "$targets scrape targets, all up"
rules=$(curl -sf "$PROM/api/v1/rules" | jq '[.data.groups[].rules[]] | length')
[[ $rules -ge 8 ]] || fail "alert rules loaded ($rules)"
ok "$rules alert rules loaded"

echo "O2 metrics"
# Some series only exist after traffic (circuit breakers are created on the first routed call, labelled counters on
# the first increment) and containers may have just been recreated, so drive one booking + payment first.
USER_TOKEN=$(login normal@test.com | tail -1)
book_and_pay "$USER_TOKEN" "$(day 85)" "$(day 86)"
[[ $OUTCOME == CONFIRMED ]] || fail "booking paid through the gateway (outcome $OUTCOME)"
ok "booking $BOOKING_ID paid through the gateway (traffic for the metrics)"
collected() { [[ $(prom "count($1)") != 0 ]]; }
for metric in outbox_published_total resilience4j_circuitbreaker_state notification_messages_total \
              http_server_requests_seconds_count rabbitmq_queue_messages hikaricp_connections_active; do
  wait_until 90 "metric $metric is collected" collected "$metric"
  ok "metric $metric is collected"
done

echo "O3 Grafana"
[[ $(curl -sf "$GRAFANA/api/health" | jq -r .database) == ok ]] || fail "Grafana healthy"
ok "Grafana healthy"
found=$(curl -sf -u "${GRAFANA_ADMIN_USER:-admin}:$GRAFANA_ADMIN_PASSWORD" "$GRAFANA/api/search?query=Hotel%20Booking" | jq 'length')
[[ $found -ge 1 ]] || fail "provisioned dashboard exists"
ok "provisioned dashboard 'Hotel Booking — overview' exists"

echo "O4 distributed trace through the gateway"
[[ ${TRACING_EXPORT_ENABLED:-false} == true ]] || fail "TRACING_EXPORT_ENABLED=true in .env (traces are not exported otherwise)"
SINCE=$(( $(date +%s) * 1000000 ))
request POST /api/customer/hotels/search "" "{\"city\":\"Hanoi\",\"checkIn\":\"$(day 30)\",\"checkOut\":\"$(day 31)\",\"rooms\":1,\"guests\":2}"
expect 200 "search through the gateway"
OP="http%20post%20%2Fapi%2Fcustomer%2Fhotels%2Fsearch"
gateway_and_booking() {
  curl -sf "$JAEGER/api/traces?service=booking-service&operation=$OP&start=$SINCE&limit=20" \
    | jq -e '[.data[] | select(([.processes[].serviceName] | index("api-gateway")) != null)] | length > 0' >/dev/null
}
wait_until 60 "a trace of this search spans api-gateway and booking-service in Jaeger" gateway_and_booking
TRACE=$(curl -sf "$JAEGER/api/traces?service=booking-service&operation=$OP&start=$SINCE&limit=20" \
  | jq -r '[.data[] | select(([.processes[].serviceName] | index("api-gateway")) != null)][0].traceID')
ok "Jaeger trace $TRACE spans api-gateway and booking-service"

echo "All $pass checks passed."
