#!/usr/bin/env bash
# Crash / restart / messaging resilience against a running `docker compose` stack (dev profile). Complements
# failure-injection.sh (graceful stops) with hard kills and broker-level faults:
#   R1 MySQL restart          -> the gateway answers 5xx while it is down, no half-written booking, everything works
#                                again after it is back
#   R2 Booking killed (-9)    -> with RabbitMQ down: committed events stay in the outbox, an overdue hold is expired
#      while RabbitMQ is down    after the restart, outbox drains and Renter receives the confirmation exactly once
#   R3 Renter killed (-9)     -> events queue up, are consumed after the restart; a re-published duplicate event is
#                                ignored (processed_events)
#   R4 Poison messages        -> malformed envelopes go to the Renter and Notification DLQs, valid traffic continues
#      and the gateway reaches the restarted container although its IP changed (upstream DNS cache capped at 5 s)
#   R5 Two Renter instances   -> clicks on both instances respect the daily budget and the wallet; a restart keeps
#                                today's spend (no in-memory state, no reset job)
# Requires: curl, jq, docker compose, a .env next to docker-compose.yml. Takes a few minutes. Leaves the stack running
# with one Renter instance and purges only the dead letters it created itself.
set -euo pipefail
cd "$(dirname "$0")/.."
source scripts/lib/common.sh
set -a; . ./.env; set +a

sql() { $COMPOSE exec -T mysql mysql -N -B -uroot -p"$MYSQL_ROOT_PASSWORD" "$1" -e "$2" 2>/dev/null; }
pending_outbox() { sql booking_db "SELECT COUNT(*) FROM outbox_events WHERE published_at IS NULL"; }
outbox_drained() { [[ $(pending_outbox) == 0 ]]; }
healthy() { [[ $($COMPOSE ps "$1" --format '{{.Status}}' | grep -c '(healthy)') -ge ${2:-1} ]]; }
wait_healthy() { wait_until 240 "$1 healthy" healthy "$1" "${2:-1}"; }
queue_empty() { [[ $(queue_depth "$1") == 0 ]]; }
queue_at_least() { [[ $(queue_depth "$1") -ge $2 ]]; }
rabbit_publish() { # ROUTING_KEY PAYLOAD
  $COMPOSE exec -T rabbitmq rabbitmqadmin -u "$RABBITMQ_USERNAME" -p "$RABBITMQ_PASSWORD" publish exchange=hotel.events \
    routing_key="$1" payload="$2" properties='{"content_type":"application/json","delivery_mode":2}' >/dev/null
}
on_exit() {
  $COMPOSE start rabbitmq booking renter mysql >/dev/null 2>&1 || true
  $COMPOSE up -d --no-build --scale renter=1 renter >/dev/null 2>&1 || true
}
trap on_exit EXIT
offset=$((76 + RANDOM % 4))   # dev seed inventory covers 90 days; failure-injection uses 25..75
next_dates() { CHECK_IN=$(day "$offset"); CHECK_OUT=$(day $((offset + 1))); offset=$((offset + 1)); }

echo "== setup"
USER_TOKEN=$(login normal@test.com | tail -1)
OWNER_TOKEN=$(login owner@test.com | tail -1)
DLQ_RENTER_BEFORE=$(queue_depth renter.booking-events.dlq)
DLQ_NOTIFY_BEFORE=$(queue_depth notification.requests.dlq)

echo "== R1 MySQL restart"
$COMPOSE stop -t 10 mysql >/dev/null 2>&1
next_dates
code=$(curl -s -o /tmp/r1-body -m 45 -w '%{http_code}' -X POST "$BASE/api/customer/bookings" -H "Authorization: Bearer $USER_TOKEN" \
  -H 'Content-Type: application/json' \
  --data "{\"hotelId\":1,\"roomTypeId\":1,\"checkIn\":\"$CHECK_IN\",\"checkOut\":\"$CHECK_OUT\",\"rooms\":1,\"guestCount\":1,\"paymentMethod\":\"VNPAY\"}" || true)
[[ $code =~ ^5 ]] || fail "booking while MySQL is down answers 5xx within 45s (got '$code': $(head -c 300 /tmp/r1-body))"
ok "booking while MySQL is down: the gateway answers HTTP $code within its timeout"
$COMPOSE start mysql >/dev/null 2>&1
wait_healthy mysql; wait_healthy booking; wait_healthy renter; wait_healthy auth
ok "MySQL back; auth, booking and renter healthy again without a restart"
# the in-flight request may have committed once MySQL returned (the client then retries with its Idempotency-Key);
# it must never leave a booking without its payment order or rooms without a booking
[[ $(sql booking_db "SELECT COUNT(*) FROM bookings b LEFT JOIN payments p ON p.booking_id = b.id WHERE p.id IS NULL") == 0 ]] \
  || fail "every booking has its payment order"
[[ $(sql booking_db "SELECT COUNT(*) FROM room_inventory WHERE reserved_rooms < 0 OR reserved_rooms > total_rooms") == 0 ]] \
  || fail "inventory within bounds"
ok "no half-written booking: every booking has its payment order, inventory within bounds"
next_dates; book_and_pay "$USER_TOKEN" "$CHECK_IN" "$CHECK_OUT"
[[ $OUTCOME == CONFIRMED ]] || fail "booking + payment after MySQL restart (outcome $OUTCOME)"
wait_until 60 "owner sees booking $BOOKING_ID after MySQL restart" owner_sees_booking "$OWNER_TOKEN" "$BOOKING_ID"
ok "booking $BOOKING_ID confirmed and delivered to Renter after the restart"

echo "== R2 Booking killed with RabbitMQ down"
$COMPOSE stop -t 10 rabbitmq >/dev/null 2>&1
next_dates; book_and_pay "$USER_TOKEN" "$CHECK_IN" "$CHECK_OUT"
[[ $OUTCOME == CONFIRMED ]] || fail "payment commits while RabbitMQ is down"
R2_BOOKING=$BOOKING_ID
next_dates
request POST /api/customer/bookings "$USER_TOKEN" \
  "{\"hotelId\":1,\"roomTypeId\":1,\"checkIn\":\"$CHECK_IN\",\"checkOut\":\"$CHECK_OUT\",\"rooms\":1,\"guestCount\":1,\"paymentMethod\":\"MOMO\"}"
[[ $status == 200 ]] || fail "hold created while RabbitMQ is down"
HOLD_ID=$(echo "$body" | jq -er .bookingId)
RESERVED_BEFORE=$(sql booking_db "SELECT reserved_rooms FROM room_inventory WHERE room_type_id = 1 AND stay_date = '$CHECK_IN'")
[[ $(pending_outbox) -gt 0 ]] || fail "events are waiting in the outbox"
ok "booking $R2_BOOKING confirmed and hold $HOLD_ID created with RabbitMQ down ($(pending_outbox) events in the outbox)"
$COMPOSE kill -s KILL booking >/dev/null 2>&1
sql booking_db "UPDATE bookings SET hold_expires_at = NOW(3) - INTERVAL 1 MINUTE WHERE id = $HOLD_ID" >/dev/null
ok "booking service killed with SIGKILL; hold $HOLD_ID made overdue while it is down"
$COMPOSE start rabbitmq >/dev/null 2>&1; wait_healthy rabbitmq
$COMPOSE start booking >/dev/null 2>&1; wait_healthy booking
gateway_reaches_booking() { request GET /api/customer/bookings "$USER_TOKEN"; [[ $status == 200 ]]; }
wait_until 30 "gateway routes to the restarted booking container (new IP)" gateway_reaches_booking
ok "gateway reaches the restarted booking container within seconds (upstream DNS cache capped)"
wait_until 120 "outbox drained after restart" outbox_drained
ok "outbox drained after the restart (at-least-once relay survived the crash)"
wait_until 90 "owner sees booking $R2_BOOKING" owner_sees_booking "$OWNER_TOKEN" "$R2_BOOKING"
[[ $(sql renter_db "SELECT COUNT(*) FROM booking_records WHERE booking_id = $R2_BOOKING") == 1 ]] || fail "one read-model row for $R2_BOOKING"
ok "Renter received booking.confirmed for $R2_BOOKING exactly once"
hold_expired() { [[ $(sql booking_db "SELECT status FROM bookings WHERE id = $HOLD_ID") == EXPIRED ]]; }
wait_until 90 "hold $HOLD_ID expired by the restarted job" hold_expired
RESERVED_AFTER=$(sql booking_db "SELECT reserved_rooms FROM room_inventory WHERE room_type_id = 1 AND stay_date = '$CHECK_IN'")
[[ $RESERVED_AFTER == $((RESERVED_BEFORE - 1)) ]] || fail "expired hold released its room ($RESERVED_BEFORE -> $RESERVED_AFTER)"
ok "overdue hold expired after the crash and released its room once ($RESERVED_BEFORE -> $RESERVED_AFTER)"

echo "== R3 Renter killed, events queue up, duplicate event"
$COMPOSE kill -s KILL renter >/dev/null 2>&1
IDS=()
for _ in 1 2 3; do next_dates; book_and_pay "$USER_TOKEN" "$CHECK_IN" "$CHECK_OUT"; IDS+=("$BOOKING_ID"); done
wait_until 60 "events waiting in renter.booking-events" queue_at_least renter.booking-events 3
ok "3 confirmations wait in renter.booking-events while Renter is dead ($(queue_depth renter.booking-events) messages)"
$COMPOSE start renter >/dev/null 2>&1; wait_healthy renter
wait_until 90 "renter.booking-events drained" queue_empty renter.booking-events
for id in "${IDS[@]}"; do
  [[ $(sql renter_db "SELECT COUNT(*) FROM booking_records WHERE booking_id = $id") == 1 ]] || fail "read model row for $id"
done
ok "Renter consumed all queued events after the restart, one row each"
DUP_ID=${IDS[0]}
ENVELOPE=$(sql booking_db "SELECT payload FROM outbox_events WHERE event_type = 'booking.confirmed' AND aggregate_id = '$DUP_ID'")
EVENT_ID=$(echo "$ENVELOPE" | jq -er .eventId)
NOTES_BEFORE=$(sql renter_db "SELECT COUNT(*) FROM owner_notifications WHERE booking_id = $DUP_ID")
rabbit_publish booking.confirmed "$ENVELOPE"; rabbit_publish booking.confirmed "$ENVELOPE"
wait_until 30 "duplicates consumed" queue_empty renter.booking-events
sleep 2
[[ $(sql renter_db "SELECT COUNT(*) FROM processed_events WHERE event_id = '$EVENT_ID'") == 1 ]] || fail "event processed once"
[[ $(sql renter_db "SELECT COUNT(*) FROM owner_notifications WHERE booking_id = $DUP_ID") == "$NOTES_BEFORE" ]] || fail "no duplicate owner notification"
[[ $(sql renter_db "SELECT COUNT(*) FROM booking_records WHERE booking_id = $DUP_ID") == 1 ]] || fail "no duplicate read-model row"
ok "event $EVENT_ID re-published twice: ignored by the idempotent consumer"

echo "== R4 poison messages"
rabbit_publish booking.confirmed 'this is not json'
rabbit_publish booking.confirmed '{"eventType":"booking.confirmed","payload":null}'
dlq_grew() { [[ $(queue_depth "$1") -ge $(($2 + $3)) ]]; }
wait_until 60 "renter DLQ received 2 poison messages" dlq_grew renter.booking-events.dlq "$DLQ_RENTER_BEFORE" 2
ok "2 malformed envelopes dead-lettered to renter.booking-events.dlq"
rabbit_publish notification.requested '{"eventId":"x"}'
wait_until 60 "notification DLQ received the poison message" dlq_grew notification.requests.dlq "$DLQ_NOTIFY_BEFORE" 1
ok "malformed notification request dead-lettered to notification.requests.dlq (not retried)"
next_dates; book_and_pay "$USER_TOKEN" "$CHECK_IN" "$CHECK_OUT"
wait_until 60 "valid traffic still flows" owner_sees_booking "$OWNER_TOKEN" "$BOOKING_ID"
ok "valid events still processed after the poison messages"
$COMPOSE exec -T rabbitmq rabbitmqctl purge_queue -q renter.booking-events.dlq >/dev/null
$COMPOSE exec -T rabbitmq rabbitmqctl purge_queue -q notification.requests.dlq >/dev/null
ok "purged the dead letters created by this test"

echo "== R5 two Renter instances"
$COMPOSE up -d --no-build --scale renter=2 renter >/dev/null 2>&1
wait_healthy renter 2
ok "renter scaled to 2 instances"
START=$(date -u +%FT%TZ); END=$(date -u -d '+7 day' +%FT%TZ 2>/dev/null || date -u -v+7d +%FT%TZ)
request POST /ads/campaigns "$OWNER_TOKEN" \
  "{\"hotelId\":1,\"bidPrice\":9000,\"dailyBudget\":9000,\"totalBudget\":50000,\"startTime\":\"$START\",\"endTime\":\"$END\"}"
[[ $status == 200 ]] || fail "create campaign with total budget ($body)"
CID=$(echo "$body" | jq -er .id)
IMPS=()
for _ in $(seq 1 40); do
  request POST /ads/auction/run "" '{"city":"Hanoi","topN":3}'
  imp=$(echo "$body" | jq -r --argjson c "$CID" '[.[] | select(.campaignId == $c)][0].impressionId // empty')
  [[ -n $imp ]] && IMPS+=("$imp")
done
[[ ${#IMPS[@]} -ge 12 ]] || fail "campaign $CID won enough impressions (${#IMPS[@]})"
ok "campaign $CID (daily 9,000, total 50,000) won ${#IMPS[@]} impressions"
mapfile -t CONTAINERS < <($COMPOSE ps -q renter)
i=0
for imp in "${IMPS[@]}"; do
  c=${CONTAINERS[$((i % 2))]}; i=$((i + 1))
  docker exec "$c" wget -qO- --header 'Content-Type: application/json' --post-data "{\"impressionId\":\"$imp\"}" \
    http://127.0.0.1:8082/ads/click >/dev/null 2>&1 &
done
wait
TODAY=$(TZ=Asia/Ho_Chi_Minh date +%F)
SPENT=$(sql renter_db "SELECT COALESCE(SUM(spent),0) FROM campaign_daily_spend WHERE campaign_id = $CID AND spend_date = '$TODAY'")
LEDGER=$(sql renter_db "SELECT COALESCE(-SUM(amount),0) FROM wallet_ledger WHERE campaign_id = $CID AND entry_type = 'CLICK_CHARGE'")
BALANCE=$(sql renter_db "SELECT balance FROM campaign_wallets WHERE campaign_id = $CID")
CHARGED=$(sql renter_db "SELECT COUNT(*) FROM wallet_ledger WHERE campaign_id = $CID AND entry_type = 'CLICK_CHARGE'")
CLICKS=$(sql renter_db "SELECT COUNT(*) FROM ads_click_log WHERE campaign_id = $CID")
awk -v s="$SPENT" 'BEGIN{exit !(s > 0 && s <= 9000)}' || fail "today's spend within the daily budget ($SPENT)"
awk -v s="$SPENT" -v l="$LEDGER" -v b="$BALANCE" 'BEGIN{exit !(s == l && b == 50000 - l)}' \
  || fail "spend $SPENT, ledger $LEDGER, balance $BALANCE reconcile"
ok "${#IMPS[@]} clicks over 2 instances: $CHARGED charged, spent $SPENT <= 9000, ledger = spend, balance $BALANCE = 50000 - spend"
[[ $CLICKS -ge ${#IMPS[@]} ]] || fail "every click was logged ($CLICKS of ${#IMPS[@]})"
ok "every click was logged ($CLICKS); the ones over the daily budget were not charged"
$COMPOSE restart renter >/dev/null 2>&1; wait_healthy renter 2
request GET /ads/campaigns/active "$OWNER_TOKEN"
VIEW_SPENT=$(echo "$body" | jq -r --argjson c "$CID" '.[] | select(.id == $c) | .spentToday')
awk -v a="$VIEW_SPENT" -v b="$SPENT" 'BEGIN{exit !(a == b)}' || fail "spentToday survives a restart ($VIEW_SPENT vs $SPENT)"
ok "after restarting both instances spentToday is still $VIEW_SPENT (no reset, no in-memory state)"
$COMPOSE up -d --no-build --scale renter=1 renter >/dev/null 2>&1; wait_healthy renter
ok "renter scaled back to 1 instance"

echo "All $pass checks passed."
