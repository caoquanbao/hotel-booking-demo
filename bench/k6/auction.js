// Sponsored-listing auction load: random city, top 3 slots. Each run ranks the city's funded campaigns and writes one
// impression row per slot.
//   docker run --rm -i --network hotel-booking_default grafana/k6 run - < bench/k6/auction.js
import http from 'k6/http';
import { check } from 'k6';

const RENTER = __ENV.RENTER_URL || 'http://renter:8082';
const CITIES = ['Hanoi', 'HCM', 'Da Nang', 'Hue', 'Nha Trang', 'Hoi An', 'Da Lat', 'Can Tho', 'Hai Phong', 'Vung Tau'];

export const options = {
  scenarios: {
    auction: { executor: 'constant-vus', vus: Number(__ENV.VUS || 20), duration: __ENV.DURATION || '60s' },
  },
  summaryTrendStats: ['avg', 'p(50)', 'p(95)', 'p(99)', 'max'],
  thresholds: { http_req_failed: ['rate<0.01'] },
};

export default function () {
  const city = CITIES[Math.floor(Math.random() * CITIES.length)];
  const res = http.post(`${RENTER}/ads/auction/run`, JSON.stringify({ city, topN: 3 }),
    { headers: { 'Content-Type': 'application/json' } });
  check(res, { 'status 200 with 3 slots': (r) => r.status === 200 && r.json().length === 3 });
}
