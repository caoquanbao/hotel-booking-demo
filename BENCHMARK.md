# BENCHMARK

Every number below comes from an actual run on the machine described here. Local single-machine numbers do not
predict production capacity; they are used only to compare before/after on the same setup.

## Setup (run of 2026-12-18)

* Machine: cloud container, 4 vCPU (Intel Xeon @ 2.10 GHz), 15 GiB RAM. The load generator, MySQL and all services
  share these 4 vCPUs.
* Stack: `docker compose` (dev profile), MySQL 8.4.13 with default settings, images built from the commit under test.
* Tool: k6 from the `grafana/k6` image, inside the compose network, calling the Booking service directly
  (`http://booking:8081`). The gateway is bypassed on purpose: its per-IP rate limit (search 10/s, burst 20) would
  throttle a single load generator, which measures the limiter, not the service.
* Dataset (`bench/seed-dataset.sql`, `@hotels=1000, @room_types=10, @days=60, @bookings=100000`) on top of the dev seed:
  1,004 hotels in 10 cities, 10,007 room types, 600,630 inventory rows, 100,007 bookings.

```bash
set -a; . ./.env; set +a
(echo "SET @hotels=1000, @room_types=10, @days=60, @bookings=100000;"; cat bench/seed-dataset.sql) \
  | docker compose exec -T mysql mysql -uroot -p"$MYSQL_ROOT_PASSWORD" booking_db
docker run --rm -i --network hotel-booking_default -e VUS=20 -e DURATION=60s grafana/k6 run - < bench/k6/search.js
```

Each measurement: 10 s warm-up at 5 VUs (discarded), then 60 s at 20 VUs, random city and dates (1–3 nights).

## 1. Hotel search: inventory and popularity aggregation

**Finding.** The search query aggregated `room_inventory` for the date range with a `GROUP BY room_type_id` over all
hotels, and counted bookings per hotel over the whole `bookings` table, before joining to the hotels of the requested
city. `EXPLAIN ANALYZE` for one Hanoi search: an index scan of all 600,630 inventory rows (≈650 ms) plus an aggregate
over 100,007 bookings (≈38 ms), 707 ms in total for 1,004 result rows. Cost grew with the whole catalogue, not with
the size of the result.

**Change.** Both aggregates became `LATERAL` derived tables correlated to the candidate room type / hotel, so they use
the `(room_type_id, stay_date)` and `(hotel_id, status)` indexes and only touch rows of hotels in the requested city.
Results are identical (same columns, same NULL/0 handling; the Booking test suite, including the search tests, passes:
31 tests, 0 failures). Same query, `EXPLAIN ANALYZE`: **28.6 ms**.

| Search, 20 VUs, 60 s | Before | After |
|---|---|---|
| Requests (errors) | 103 (0) | 4,963 (0) |
| Throughput | 1.6 req/s | 82.5 req/s |
| Latency avg | 12.24 s | 242 ms |
| p50 / p95 / p99 | 12.32 s / 14.02 s / 14.37 s | 234 ms / 401 ms / 473 ms |
| max | 14.56 s | 574 ms |

Before the change the 20 concurrent searches queued behind MySQL, which spent its CPU on full inventory scans; latency
was almost entirely waiting. After: ~50× the throughput on the same machine.

Remaining costs (not changed, measured only by reasoning, not benchmarked): the location filter is `LIKE '%city%'`
(kept for compatibility with the original API), so hotels are scanned (1k rows, cheap at this size); each search returns
and ranks every room type of the city in Java before paging (≈1,000 rows here). Popularity is still counted per
request; a counter maintained on confirmation would make it O(1) if hotels accumulate very many bookings.

## 2. Booking contention: last rooms of one night

200 booking attempts from 50 concurrent VUs (two seeded customers) for one night of one room type whose inventory was
set to `total_rooms = 10, reserved_rooms = 0`:

```bash
docker run --rm -i --network hotel-booking_default -e ROOM_TYPE_ID=1000000 -e HOTEL_ID=100001 \
  -e CHECK_IN=<date> grafana/k6 run - < bench/k6/booking-contention.js
```

| Result | Value |
|---|---|
| Bookings created (201) | **10** |
| Rejected as sold out (409) | 190 |
| Other statuses / errors | 0 |
| `room_inventory` afterwards | `total_rooms = 10, reserved_rooms = 10` |
| Bookings rows for that night | 10 × `PENDING_PAYMENT` |
| Latency avg / p50 / p95 / p99 | 365 ms / 195 ms / 990 ms / 1.19 s |
| Throughput | 91 req/s |

No overbooking and no lost reservation under contention (invariants 1 and 2); the conditional `UPDATE` serialises on
the inventory row, which shows as the p95/p99 tail. The same property is covered deterministically by
`Booking_Service` `ConcurrencyTest` (scenarios A–E).

## Not measured

Payment callback throughput, ads auction latency, the gateway overhead, Hikari pool saturation and larger datasets
(10k hotels / 1M bookings) were not run. They should be measured the same way before any claim is made about them.
