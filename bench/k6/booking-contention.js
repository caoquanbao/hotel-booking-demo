// Many customers race for the last rooms of one room type on one night (invariants 1 and 2 under load).
// setup() logs in the two seeded customers; every iteration tries to book 1 room on the same night.
// Afterwards check in MySQL that reserved_rooms <= total_rooms and that the number of 201s equals the rooms that
// were free (see BENCHMARK.md for the exact commands).
//   docker run --rm -i --network hotel-booking_default -e ROOM_TYPE_ID=1000000 -e HOTEL_ID=100001 -e CHECK_IN=2027-01-20 \
//     grafana/k6 run - < bench/k6/booking-contention.js
import http from 'k6/http';
import { check } from 'k6';
import { Counter } from 'k6/metrics';

const BOOKING = __ENV.BOOKING_URL || 'http://booking:8081';
const AUTH = __ENV.AUTH_URL || 'http://auth:8080';
const PASSWORD = __ENV.DEV_SEED_PASSWORD || 'Demo@12345';
const created = new Counter('bookings_created');
const soldOut = new Counter('bookings_rejected_sold_out');
const other = new Counter('bookings_other_status');

export const options = {
  scenarios: {
    race: {
      executor: 'shared-iterations',
      vus: Number(__ENV.VUS || 50),
      iterations: Number(__ENV.ATTEMPTS || 200),
      maxDuration: '2m',
    },
  },
  summaryTrendStats: ['avg', 'p(50)', 'p(95)', 'p(99)', 'max'],
};

export function setup() {
  return ['normal@test.com', 'user2@test.com'].map((email) => {
    const res = http.post(`${AUTH}/api/auth/login`, JSON.stringify({ email, password: PASSWORD }),
      { headers: { 'Content-Type': 'application/json' } });
    if (res.status !== 200) throw new Error(`login ${email}: ${res.status}`);
    return res.json('accessToken');
  });
}

export default function (tokens) {
  const checkIn = __ENV.CHECK_IN;
  const checkOut = new Date(Date.parse(checkIn) + 86400000).toISOString().slice(0, 10);
  const body = JSON.stringify({
    hotelId: Number(__ENV.HOTEL_ID), roomTypeId: Number(__ENV.ROOM_TYPE_ID),
    checkIn, checkOut, rooms: 1, guestCount: 1, paymentMethod: 'VNPAY',
  });
  const token = tokens[__ITER % tokens.length];
  const res = http.post(`${BOOKING}/api/customer/bookings`, body, {
    headers: { 'Content-Type': 'application/json', Authorization: `Bearer ${token}` },
    responseCallback: http.expectedStatuses(200, 201, 409),
  });
  if (res.status === 201 || res.status === 200) created.add(1);
  else if (res.status === 409) soldOut.add(1);
  else other.add(1);
  check(res, { 'created or sold out': (r) => [200, 201, 409].includes(r.status) });
}
