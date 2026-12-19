// Uncontended booking creation over a large catalogue: random bench room type, random dates (1-2 nights, 1 room).
// Measures the cost of the hold path (validation, all-nights conditional UPDATE, pricing, booking + payment rows,
// outbox) when requests rarely collide.
//   docker run --rm -i --network hotel-booking_default -e ROOM_TYPES=100000 grafana/k6 run - < bench/k6/booking-throughput.js
import http from 'k6/http';
import { check } from 'k6';
import { Counter } from 'k6/metrics';

const BOOKING = __ENV.BOOKING_URL || 'http://booking:8081';
const AUTH = __ENV.AUTH_URL || 'http://auth:8080';
const PASSWORD = __ENV.DEV_SEED_PASSWORD || 'Demo@12345';
const ROOM_TYPES = Number(__ENV.ROOM_TYPES || 100000);
const PER_HOTEL = Number(__ENV.ROOM_TYPES_PER_HOTEL || 10);
const DAYS = Number(__ENV.DAYS || 55);
const created = new Counter('bookings_created');
const soldOut = new Counter('bookings_rejected_sold_out');
const other = new Counter('bookings_other_status');

export const options = {
  scenarios: {
    book: { executor: 'constant-vus', vus: Number(__ENV.VUS || 20), duration: __ENV.DURATION || '60s' },
  },
  summaryTrendStats: ['avg', 'p(50)', 'p(95)', 'p(99)', 'max'],
  thresholds: { bookings_other_status: ['count<1'] },
};

function isoDate(offsetDays) {
  return new Date(Date.now() + offsetDays * 86400000).toISOString().slice(0, 10);
}

export function setup() {
  return ['normal@test.com', 'user2@test.com'].map((email) => {
    const res = http.post(`${AUTH}/api/auth/login`, JSON.stringify({ email, password: PASSWORD }),
      { headers: { 'Content-Type': 'application/json' } });
    if (res.status !== 200) throw new Error(`login ${email}: ${res.status}`);
    return res.json('accessToken');
  });
}

export default function (tokens) {
  const idx = Math.floor(Math.random() * ROOM_TYPES);
  const start = 1 + Math.floor(Math.random() * (DAYS - 3));
  const body = JSON.stringify({
    hotelId: 100001 + Math.floor(idx / PER_HOTEL),
    roomTypeId: 1000000 + idx,
    checkIn: isoDate(start),
    checkOut: isoDate(start + 1 + Math.floor(Math.random() * 2)),
    rooms: 1,
    guestCount: 1,
    paymentMethod: Math.random() < 0.5 ? 'VNPAY' : 'MOMO',
  });
  const res = http.post(`${BOOKING}/api/customer/bookings`, body, {
    headers: { 'Content-Type': 'application/json', Authorization: `Bearer ${tokens[__VU % tokens.length]}` },
  });
  if (res.status === 200 || res.status === 201) created.add(1);
  else if (res.status === 409) soldOut.add(1);
  else other.add(1);
  check(res, { 'created or sold out': (r) => [200, 201, 409].includes(r.status) });
}
