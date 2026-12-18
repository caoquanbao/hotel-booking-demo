// Hotel search load test. Runs inside the compose network against the Booking service directly (the gateway's
// per-IP rate limit would otherwise throttle a single load generator), or against BASE_URL.
//   docker run --rm -i --network hotel-booking_default -e BASE_URL=http://booking:8081 grafana/k6 run - < bench/k6/search.js
import http from 'k6/http';
import { check } from 'k6';

const BASE = __ENV.BASE_URL || 'http://booking:8081';
const CITIES = ['Hanoi', 'HCM', 'Da Nang', 'Hue', 'Nha Trang', 'Hoi An', 'Da Lat', 'Can Tho', 'Hai Phong', 'Vung Tau'];

export const options = {
  scenarios: {
    search: {
      executor: 'constant-vus',
      vus: Number(__ENV.VUS || 20),
      duration: __ENV.DURATION || '60s',
      startTime: '0s',
    },
  },
  summaryTrendStats: ['avg', 'p(50)', 'p(95)', 'p(99)', 'max'],
  thresholds: { http_req_failed: ['rate<0.01'] },
};

function isoDate(offsetDays) {
  const d = new Date(Date.now() + offsetDays * 86400000);
  return d.toISOString().slice(0, 10);
}

export default function () {
  const start = 1 + Math.floor(Math.random() * 40);
  const body = JSON.stringify({
    location: CITIES[Math.floor(Math.random() * CITIES.length)],
    checkIn: isoDate(start),
    checkOut: isoDate(start + 1 + Math.floor(Math.random() * 3)),
    rooms: 1,
    guestCount: 2,
  });
  const res = http.post(`${BASE}/api/customer/hotels/search`, body, { headers: { 'Content-Type': 'application/json' } });
  check(res, { 'status 200': (r) => r.status === 200 });
}
