# BENCHMARK

Status: **not yet run.** Numbers will only be added here after an actual run; nothing below is a result.

## Method (planned, milestone M8)

* Tool: k6 (run from the `grafana/k6` Docker image; k6 is not installed on the host).
* Targets: hotel search, booking creation (incl. contention on one room type), payment callback, ads auction.
* Dataset sizes: small (100 hotels / 1k room types / 10k bookings), medium (1k / 10k / 100k), large (10k / 100k / 1M) — large only if the machine allows; the generator is configurable.
* Each run records: machine (CPU, RAM), dataset, VUs, duration, warm-up, RPS, p50/p95/p99, error rate, DB queries per request, CPU/memory, Hikari pool usage, cache hit rate.
* Before/after comparisons use the same dataset, same machine, same k6 script and warm-up.
* Local single-machine results do not predict production capacity; they are used only for relative comparison.

## Results

_None yet._
