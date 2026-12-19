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

## 3. Large dataset: 10k hotels / 100k room types / 1M bookings (run of 2026-12-19)

Same machine, stack, tool and method as above (10 s warm-up discarded, then 60 s at 20 VUs; raw k6 summaries, `docker
stats` samples every 5 s and `EXPLAIN ANALYZE` output are in `bench/results/`). New scripts: `bench/k6/booking-throughput.js`
(uncontended holds on random room types and dates), `bench/k6/auction.js` (random city, top 3), `bench/seed-ads.sql`
(mirrors the bench hotels into Renter with 2 funded campaigns each) and `bench/run-k6.sh` (runs k6 and samples CPU/RAM).

```bash
(echo "SET @hotels=10000, @room_types=10, @days=60, @bookings=1000000;"; cat bench/seed-dataset.sql) \
  | docker compose exec -T mysql mysql -uroot -p"$MYSQL_ROOT_PASSWORD" booking_db      # 1 min 33 s with seed-ads below
(echo "SET @hotels=10000, @campaigns_per_hotel=2;"; cat bench/seed-ads.sql) \
  | docker compose exec -T mysql mysql -uroot -p"$MYSQL_ROOT_PASSWORD" renter_db
bench/run-k6.sh bench/k6/search.js s10k -e VUS=20 -e DURATION=60s
bench/run-k6.sh bench/k6/booking-throughput.js b10k -e VUS=20 -e DURATION=60s -e ROOM_TYPES=100000
bench/run-k6.sh bench/k6/auction.js a10k -e VUS=20 -e DURATION=60s
```

Datasets: **1k** = 1,004 hotels, 10,007 room types, 600,630 inventory rows, ~100k bookings, 2,004 campaigns.
**10k** = 10,004 hotels, 100,007 room types, 6,000,630 inventory rows, 1,000,032 bookings, 20,004 campaigns
(≈1.1 GB of InnoDB data). One city holds a tenth of the catalogue (1,000 hotels / 10,000 room types at 10k).

### Scaling on the code of M12 with MySQL defaults (128 MB buffer pool)

| 20 VUs, 60 s, 0 errors in every run | 1k: req/s | p50 / p95 / p99 | 10k: req/s | p50 / p95 / p99 |
|---|---|---|---|---|
| Search (one city, 1–3 nights) | 129.2 | 155 / 227 / 265 ms | **8.0** | 2.47 / 3.17 / 3.45 s |
| Booking hold (uncontended) | 558.2 | 23 / 98 / 140 ms | 527.5 | 25 / 98 / 144 ms |
| Ads auction (one city, top 3) | 367.1 | 53 / 84 / 101 ms | **63.9** | 315 / 407 / 451 ms |

CPU (average of the samples; 400 % = all 4 vCPUs, shared with k6): search MySQL 357 %, Booking 20 %; booking holds
Booking 131 %, MySQL 127 %; auction MySQL 346 %, Renter 27 %. Memory: MySQL 0.78 GB, Booking JVM 1.3 GB (no `-Xmx`
set: the JVM default of 25 % of host RAM), Renter 0.5 GB.

* **Booking holds scale** (≈−5 %): the write path touches one room type's nights by primary key, independent of the
  catalogue size.
* **Search and auction do not**: both are MySQL-CPU-bound and get ~6–16× slower with 10× the data.

### Findings and changes (each measured before/after on the same 10k dataset)

**a) Buffer pool (configuration).** 2.5 M physical page reads during the runs: the 1.1 GB working set did not fit in
MySQL's default 128 MB buffer pool. The compose file now sets `--innodb-buffer-pool-size=${MYSQL_BUFFER_POOL_SIZE:-1G}`.
Search: 8.0 → **14.6 req/s**, p95 3.17 → 1.73 s. Auction unchanged (65.9 req/s): it was not IO-bound.

**b) Auction: missing index for the city filter (Renter `V3__hotel_location_index.sql`).** The candidate query filters
`LOWER(h.location) = LOWER(?)`; the plain `idx_hotels_location` cannot serve that expression, so MySQL started from a
scan of all 20,004 wallets (`EXPLAIN ANALYZE` 31.5 ms per auction, `bench/results/a10k-before.explain.txt`). A
functional index on `LOWER(location)` keeps the exact semantics and starts the plan from the city's 1,002 hotels
(13.2 ms, `a10k-after.explain.txt`).

| Auction, 10k, 20 VUs, 60 s | Before (1 GB pool) | After |
|---|---|---|
| Throughput | 65.9 req/s | **236.3 req/s** |
| p50 / p95 / p99 | 305 / 401 / 452 ms | 84 / 124 / 144 ms |
| CPU MySQL / Renter | 350 % / 25 % | 276 % / 96 % |

**c) Search: one inventory range read per room type instead of three probes.** Arrival restrictions (check-in row) and
the departure closure (check-out row) were separate point lookups next to the nights aggregate. They are now folded
into the same `LATERAL` range read over `[checkIn, checkOut]` with conditional aggregates. The restriction test was
extended first (min stay, max stay, closed to departure, missing night) and passes on both the old and the new query.
Single query, warm pool: 187 → 162 ms (`s10k-bp1g.explain.txt` → `s10k-after.explain.txt`).

| Search, 10k, 20 VUs, 60 s | MySQL defaults | 1 GB pool | 1 GB pool + query change |
|---|---|---|---|
| Throughput | 8.0 req/s | 14.6 req/s | **17.8 req/s** |
| p50 / p95 / p99 | 2.47 / 3.17 / 3.45 s | 1.38 / 1.73 / 1.87 s | 1.13 / 1.49 / 1.64 s |

**What still limits search (not changed).** A search reads and ranks every room type of the city (10,004 rows at
10k) and counts bookings for each of its 1,002 hotels, because ranking needs popularity, rating, distance and price for
all candidates before paging. That is O(size of the city), ~160 ms of MySQL time per request here. The next steps
would be a popularity counter maintained on confirmation/completion (removes the per-hotel `COUNT`), and/or a
precomputed availability summary per room type and date range, or caching of the first result page per
(city, dates). None was added: each is a new consistency problem and there is no product requirement for 10k-hotel
cities yet. Note the booking benchmark leaves ~32k extra holds in the dataset; search was measured after it in all
three 10k columns.

## Not measured

Payment callback throughput, the gateway overhead under load and Hikari pool saturation were not run. Results come from
one machine shared by the load generator and the whole stack; they compare before/after, they do not predict
production capacity.
