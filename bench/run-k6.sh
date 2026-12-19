#!/usr/bin/env bash
# Runs one k6 script inside the compose network and samples `docker stats` every 5 s while it runs.
#   bench/run-k6.sh <script.js> <label> [extra -e KEY=VALUE args...]
# Output: bench/results/<label>.k6.txt (k6 summary) and bench/results/<label>.stats.txt (CPU % / memory per container).
set -euo pipefail
cd "$(dirname "$0")/.."
script=$1 label=$2; shift 2
mkdir -p bench/results
docker run --rm -i --network hotel-booking_default "$@" -e VUS=5 -e DURATION=10s grafana/k6 run --quiet - < "$script" >/dev/null 2>&1 || true
( while true; do docker stats --no-stream --format '{{.Name}} {{.CPUPerc}} {{.MemUsage}}' | grep -E 'mysql|booking-1|renter-1|auth-1' ; echo '--'; sleep 5; done ) \
  > "bench/results/$label.stats.txt" 2>/dev/null &
sampler=$!
docker run --rm -i --network hotel-booking_default "$@" grafana/k6 run - < "$script" > "bench/results/$label.k6.txt" 2>&1 || true
kill $sampler 2>/dev/null || true
grep -E 'http_reqs|http_req_duration|http_req_failed|bookings_|checks' "bench/results/$label.k6.txt" | head -12
awk '$1 != "--" {gsub("%","",$2); v=$2+0; n[$1]++; s[$1]+=v; if (v > m[$1]+0) m[$1]=v; mem[$1]=$3}
     END {for (k in n) printf "  %-28s cpu avg %6.1f%%  max %6.1f%%  mem(last) %s\n", k, s[k]/n[k], m[k], mem[k]}' "bench/results/$label.stats.txt"
