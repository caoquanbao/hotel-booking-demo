#!/usr/bin/env bash
# End-to-end smoke test against a running `docker compose` stack (dev profile), through the gateway only.
# Exercises: JWKS, login, search, booking + mock payment (exactly-once confirm), the Java outbox -> RabbitMQ -> Renter
# read model and owner notification, the Node notification consumer, ad campaign/auction/click with the wallet
# ledger, and edge authentication (401 without a token).
# Requires: curl, jq, docker compose. Uses only seeded demo accounts; no real payment, e-mail or Telegram.
set -euo pipefail

BASE="${BASE_URL:-http://localhost:8000}"
PASSWORD="${DEV_SEED_PASSWORD:-Demo@12345}"
COMPOSE="${COMPOSE:-docker compose}"
pass=0
trap 'fail "unexpected error at line $LINENO"' ERR

ok()   { pass=$((pass + 1)); printf '  \033[32mok\033[0m  %s\n' "$1"; }
fail() { printf '  \033[31mFAIL\033[0m %s\n' "$1" >&2; exit 1; }
day()  { date -u -d "+$1 day" +%F 2>/dev/null || date -u -v+"$1"d +%F; }

# request METHOD PATH [TOKEN] [JSON]  -> sets $status and $body
request() {
  local method=$1 path=$2 token=${3:-} data=${4:-} out
  local args=(-sS -o /tmp/smoke-body -w '%{http_code}' -X "$method" -H 'Accept: application/json')
  [[ -n $token ]] && args+=(-H "Authorization: Bearer $token")
  [[ -n $data ]] && args+=(-H 'Content-Type: application/json' --data "$data")
  out=$(curl "${args[@]}" "$BASE$path") || fail "$method $path: connection failed"
  status=$out
  body=$(cat /tmp/smoke-body)
}
expect() { [[ $status == "$1" ]] || fail "$2 (HTTP $status: $(echo "$body" | head -c 300))"; ok "$2"; }

login() {
  request POST /api/auth/login "" "{\"email\":\"$1\",\"password\":\"$PASSWORD\"}"
  expect 200 "login $1"
  echo "$body" | jq -er .accessToken
}

echo "Smoke test against $BASE"

request GET /.well-known/jwks.json
expect 200 "JWKS is served through the gateway"

request GET /api/customer/bookings
expect 401 "protected route without a token is refused at the edge"

USER_TOKEN=$(login normal@test.com | tail -1)
OWNER_TOKEN=$(login owner@test.com | tail -1)

CHECK_IN=$(day 20); CHECK_OUT=$(day 22)
request POST /api/customer/hotels/search "" \
  "{\"location\":\"Hanoi\",\"checkIn\":\"$CHECK_IN\",\"checkOut\":\"$CHECK_OUT\",\"rooms\":1,\"guestCount\":2}"
expect 200 "search Hanoi"
echo "$body" | jq -e '[.. | objects | select(has("hotelId")) | .hotelId] | index(1) != null' >/dev/null \
  || fail "search result contains hotel 1"
ok "search result contains seeded hotel 1"

request POST /api/customer/bookings "$USER_TOKEN" \
  "{\"hotelId\":1,\"roomTypeId\":1,\"checkIn\":\"$CHECK_IN\",\"checkOut\":\"$CHECK_OUT\",\"rooms\":1,\"guestCount\":2,\"paymentMethod\":\"VNPAY\"}"
[[ $status == 200 || $status == 201 ]] || fail "create booking (HTTP $status: $body)"; ok "create booking (holds inventory)"
BOOKING_ID=$(echo "$body" | jq -er '.bookingId // .data.bookingId')
ORDER_ID=$(echo "$body" | jq -er '.paymentOrderId // .data.paymentOrderId')
echo "     booking $BOOKING_ID, payment order $ORDER_ID"

request POST "/api/mock-payments/vnpay/$ORDER_ID/complete?result=success"
expect 200 "mock VNPAY callback"
[[ $(echo "$body" | jq -r .outcome) == CONFIRMED ]] || fail "first callback confirms ($body)"
ok "first callback confirms the booking"
request POST "/api/mock-payments/vnpay/$ORDER_ID/complete?result=success"
[[ $(echo "$body" | jq -r .outcome) == DUPLICATE ]] || fail "duplicate callback is a no-op ($body)"
ok "duplicate callback is a no-op"

# Booking outbox -> RabbitMQ -> Renter read model -> owner notification (asynchronous)
found=false
for _ in $(seq 1 30); do
  request GET "/renter/notifications?hotelId=1&limit=50" "$OWNER_TOKEN"
  if [[ $status == 200 ]] && echo "$body" | jq -e --argjson id "$BOOKING_ID" '[.. | objects | select(.bookingId? == $id)] | length > 0' >/dev/null; then
    found=true; break
  fi
  sleep 1
done
$found || fail "owner sees the booking notification in Renter (last HTTP $status: $(echo "$body" | head -c 300))"
ok "booking.confirmed reached Renter: owner notification for booking $BOOKING_ID"

# Ads: campaign funds a wallet, public auction, click charges the wallet once
START=$(date -u +%FT%TZ); END=$(date -u -d '+7 day' +%FT%TZ 2>/dev/null || date -u -v+7d +%FT%TZ)
request POST /ads/campaigns "$OWNER_TOKEN" \
  "{\"hotelId\":1,\"bidPrice\":5000,\"dailyBudget\":100000,\"startTime\":\"$START\",\"endTime\":\"$END\"}"
[[ $status == 200 || $status == 201 ]] || fail "create campaign (HTTP $status: $body)"
CAMPAIGN_ID=$(echo "$body" | jq -er '.id // .data.id')
ok "owner creates campaign $CAMPAIGN_ID (wallet funded)"

request POST /ads/auction/run "" '{"city":"Hanoi","topN":3}'
expect 200 "public auction for Hanoi"
# one ad per hotel: on a re-run an older campaign of hotel 1 may win the slot, so use whichever won it
AD=$(echo "$body" | jq -c '[.. | objects | select(.hotelId? == 1 and has("impressionId"))][0]')
[[ $AD != null ]] || fail "auction shows an ad for hotel 1 ($body)"
IMPRESSION=$(echo "$AD" | jq -r .impressionId); AD_CAMPAIGN=$(echo "$AD" | jq -r .campaignId)
ok "auction returns an ad for hotel 1 (campaign $AD_CAMPAIGN)"
request POST /ads/click "" "{\"impressionId\":\"$IMPRESSION\"}"
expect 200 "click on the impression"
[[ $(echo "$body" | jq -r '.charged // .data.charged') == true ]] || fail "first click is charged ($body)"
request POST /ads/click "" "{\"impressionId\":\"$IMPRESSION\"}"
[[ $(echo "$body" | jq -r '.duplicate // .data.duplicate') == true ]] || fail "second click is a duplicate ($body)"
ok "click charged once, repeat click flagged duplicate"
request GET "/ads/campaigns/$AD_CAMPAIGN/wallet" "$OWNER_TOKEN"
expect 200 "wallet view"
echo "$body" | jq -e --arg ref "click:$IMPRESSION" '[.. | objects | select(.reference? == $ref)] | length == 1' >/dev/null \
  || fail "exactly one ledger row for click:$IMPRESSION ($body)"
ok "wallet ledger has exactly one row for the click"

# Notification consumer drained its queue and nothing was dead-lettered
sleep 3
queues=$($COMPOSE exec -T rabbitmq rabbitmqctl list_queues -q name messages 2>/dev/null)
echo "$queues" | awk '$1 ~ /\.dlq$/ && $2 != 0 {bad=1} END {exit bad}' || fail "dead-letter queues are empty: $queues"
ok "no message was dead-lettered"
echo "$queues" | awk '$1 == "notification.requests" && $2 == 0 {found=1} END {exit !found}' \
  || fail "notification.requests drained: $queues"
ok "notification service drained notification.requests"

echo "All $pass checks passed."
