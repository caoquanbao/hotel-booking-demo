# Shared helpers for the scripts that drive the compose stack through the gateway. Source, do not execute.
# shellcheck shell=bash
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


# queue_depth NAME -> number of ready+unacked messages in a RabbitMQ queue
queue_depth() {
  $COMPOSE exec -T rabbitmq rabbitmqctl list_queues -q name messages 2>/dev/null | awk -v q="$1" '$1 == q {print $2}'
}

# wait_until SECONDS DESCRIPTION COMMAND... -> polls COMMAND every second
wait_until() {
  local timeout=$1 what=$2; shift 2
  for _ in $(seq 1 "$timeout"); do
    if "$@" >/dev/null 2>&1; then return 0; fi
    sleep 1
  done
  fail "$what (not true after ${timeout}s)"
}

# book_and_pay TOKEN CHECK_IN CHECK_OUT -> sets BOOKING_ID ORDER_ID OUTCOME
book_and_pay() {
  request POST /api/customer/bookings "$1" \
    "{\"hotelId\":1,\"roomTypeId\":1,\"checkIn\":\"$2\",\"checkOut\":\"$3\",\"rooms\":1,\"guestCount\":2,\"paymentMethod\":\"VNPAY\"}"
  [[ $status == 200 || $status == 201 ]] || fail "create booking (HTTP $status: $body)"
  BOOKING_ID=$(echo "$body" | jq -er '.bookingId // .data.bookingId')
  ORDER_ID=$(echo "$body" | jq -er '.paymentOrderId // .data.paymentOrderId')
  request POST "/api/mock-payments/vnpay/$ORDER_ID/complete?result=success"
  [[ $status == 200 ]] || fail "mock payment (HTTP $status: $body)"
  OUTCOME=$(echo "$body" | jq -r .outcome)
}

# owner_sees_booking TOKEN BOOKING_ID -> success when Renter shows the owner notification for the booking
owner_sees_booking() {
  request GET "/renter/notifications?hotelId=1&limit=100" "$1"
  [[ $status == 200 ]] && echo "$body" | jq -e --argjson id "$2" '[.. | objects | select(.bookingId? == $id)] | length > 0' >/dev/null
}
