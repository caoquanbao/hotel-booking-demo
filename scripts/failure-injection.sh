#!/usr/bin/env bash
# Failure injection against a running `docker compose` stack (dev profile). Stops one dependency at a time, drives a
# booking + payment through the gateway, restarts the dependency and checks that nothing was lost or duplicated:
#   F1 RabbitMQ down   -> booking and payment still commit; events wait in the outbox and are delivered afterwards
#   F2 Notification down -> payment unaffected; notification requests wait in their queue and drain on restart
#   F3 Renter down     -> booking.confirmed waits in Renter's queue; owner notification appears after restart
#   F4 Redis down      -> login (in-memory fallback limiter), search, booking, payment keep working; Notification
#                         retries until its idempotency store is back
# Invariant 6: a failing downstream never rolls back a committed payment or booking.
# Requires: curl, jq, docker compose, a .env next to docker-compose.yml. Takes a few minutes.
set -euo pipefail
cd "$(dirname "$0")/.."
source scripts/lib/common.sh
set -a; . ./.env; set +a

sql() { $COMPOSE exec -T mysql mysql -N -B -uroot -p"$MYSQL_ROOT_PASSWORD" "$1" -e "$2" 2>/dev/null; }
pending_outbox() { sql booking_db "SELECT COUNT(*) FROM outbox_events WHERE published_at IS NULL"; }
outbox_drained() { [[ $(pending_outbox) == 0 ]]; }
queue_empty() { [[ $(queue_depth "$1") == 0 ]]; }
notifications_settled() { queue_empty notification.requests && queue_empty notification.requests.retry; }
queue_has() { [[ $(queue_depth "$1") -ge $2 ]]; }
healthy() { $COMPOSE ps "$1" --format '{{.Status}}' | grep -q '(healthy)'; }
stop() { $COMPOSE stop -t 10 "$1" >/dev/null 2>&1; echo "     stopped $1"; }
start() { $COMPOSE start "$1" >/dev/null 2>&1; wait_until 180 "$1 healthy again" healthy "$1"; echo "     $1 healthy again"; }
no_dead_letters() {
  $COMPOSE exec -T rabbitmq rabbitmqctl list_queues -q name messages 2>/dev/null | awk '$1 ~ /\.dlq$/ && $2 != 0 {bad=1} END {exit bad}'
}
offset=$((25 + RANDOM % 50))
next_dates() { CHECK_IN=$(day "$offset"); CHECK_OUT=$(day $((offset + 1))); offset=$((offset + 1)); }
on_exit() { for s in rabbitmq notification renter redis; do $COMPOSE start "$s" >/dev/null 2>&1 || true; done; }
trap on_exit EXIT

echo "Failure injection against $BASE"
USER_TOKEN=$(login normal@test.com | tail -1)
OWNER_TOKEN=$(login owner@test.com | tail -1)
wait_until 60 "notification queue empty before starting" queue_empty notification.requests

echo "F1 RabbitMQ down during booking and payment"
stop rabbitmq
next_dates; book_and_pay "$USER_TOKEN" "$CHECK_IN" "$CHECK_OUT"
[[ $OUTCOME == CONFIRMED ]] || fail "payment confirms while RabbitMQ is down (outcome $OUTCOME)"
ok "booking $BOOKING_ID created and paid while RabbitMQ is down"
[[ $(pending_outbox) -ge 1 ]] || fail "events are kept in the outbox"
ok "$(pending_outbox) event(s) waiting in booking_db.outbox_events"
start rabbitmq
wait_until 120 "outbox drained after RabbitMQ is back" outbox_drained
ok "outbox drained after RabbitMQ is back"
wait_until 120 "owner notification for booking $BOOKING_ID" owner_sees_booking "$OWNER_TOKEN" "$BOOKING_ID"
ok "booking.confirmed reached Renter after the outage"
wait_until 120 "notification requests drained" queue_empty notification.requests
ok "notification requests delivered after the outage"

echo "F2 Notification service down"
stop notification
next_dates; book_and_pay "$USER_TOKEN" "$CHECK_IN" "$CHECK_OUT"
[[ $OUTCOME == CONFIRMED ]] || fail "payment confirms while Notification is down (outcome $OUTCOME)"
ok "booking $BOOKING_ID paid while Notification is down"
wait_until 60 "notification requests queued" queue_has notification.requests 2
ok "$(queue_depth notification.requests) notification request(s) waiting in the queue"
start notification
wait_until 120 "notification requests drained" queue_empty notification.requests
ok "queue drained once Notification is back"

echo "F3 Renter service down"
stop renter
next_dates; book_and_pay "$USER_TOKEN" "$CHECK_IN" "$CHECK_OUT"
[[ $OUTCOME == CONFIRMED ]] || fail "payment confirms while Renter is down (outcome $OUTCOME)"
ok "booking $BOOKING_ID paid while Renter is down"
wait_until 60 "booking event queued for Renter" queue_has renter.booking-events 1
ok "booking.confirmed waiting in renter.booking-events"
start renter
wait_until 120 "owner notification for booking $BOOKING_ID" owner_sees_booking "$OWNER_TOKEN" "$BOOKING_ID"
ok "owner notification created once Renter is back"

echo "F4 Redis down"
stop redis
LOGIN_TOKEN=$(login user2@test.com | tail -1)
ok "login works without Redis (in-memory fallback limiter)"
request POST /api/customer/hotels/search "" \
  "{\"location\":\"Hanoi\",\"checkIn\":\"$(day 40)\",\"checkOut\":\"$(day 41)\",\"rooms\":1,\"guestCount\":1}"
expect 200 "search works without Redis (gateway rate limiter fails open)"
next_dates; book_and_pay "$LOGIN_TOKEN" "$CHECK_IN" "$CHECK_OUT"
[[ $OUTCOME == CONFIRMED ]] || fail "payment confirms while Redis is down (outcome $OUTCOME)"
ok "booking $BOOKING_ID paid while Redis is down"
start redis
wait_until 240 "notification requests drained after Redis is back" notifications_settled
ok "notification requests delivered once Redis is back"

wait_until 30 "no message dead-lettered" no_dead_letters
ok "no message was dead-lettered in any scenario"
echo "All $pass checks passed."
