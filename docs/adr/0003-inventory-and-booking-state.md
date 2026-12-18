# ADR-0003 — Authoritative inventory and booking state machine

**Status:** Accepted (M3)

## Context
Inventory existed twice: Booking decremented `room_inventory.available_rooms`, Renter's partner sync wrote
`room_inventory_daily` that Booking never read (AUDIT BUS-13/14). Reservation was a read-then-update that could
reserve some nights and not others (BUS-02) and accepted negative room counts (BUS-01). Cancel and payment paths
restored inventory with read-check-write and no lock (BUS-07). Nothing expired unpaid bookings (BUS-05) or completed stays (BUS-10).

## Decision
* **Booking owns the only inventory**: `room_inventory(total_rooms, reserved_rooms, status, restrictions)` with
  `CHECK (0 <= reserved_rooms <= total_rooms)`. The partner/channel-manager sync endpoint moved from Renter to Booking
  (same URL and JSON through the gateway) because it must compare the new total with rooms already reserved, atomically.
* **Reserve** = one conditional `UPDATE … SET reserved = reserved + n WHERE … AND status='OPEN' AND total - reserved >= n`
  over the stay; success only if `updated rows == nights`, otherwise the transaction rolls back. No row → no sale.
* **Release** happens only after a conditional state transition out of a holding state
  (`UPDATE bookings SET status=… WHERE id=? AND status=<expected>` returned 1). The losing actor of a race gets 0 and
  releases nothing, so inventory is released at most once.
* States: `PENDING_PAYMENT` (holds, expires after `booking.hold-ttl`), `CONFIRMED` (holds, paid), `COMPLETED`
  (after check-out, payout eligible), `CANCELLED`, `EXPIRED`, `PAYMENT_FAILED` (released). Legacy `PAID` = `CONFIRMED`.
* Lock order everywhere: booking row, then payment row (callbacks, cancel, expiry), so the three paths cannot deadlock.
* Jobs (expiry every 30 s, completion hourly) select candidates without locks, then process each booking in its own
  transaction behind `SELECT … FOR UPDATE` + conditional transition: safe with many instances, no leader election needed.

## Alternatives considered
* Optimistic locking (`@Version`) on an inventory entity: needs retries under contention, and multi-night updates
  would be N entity writes; the conditional UPDATE is one statement and never retries.
* Redis counters / Lua for inventory: fast, but a second source of truth next to MySQL; rejected (correctness first).
* `SELECT … FOR UPDATE` on all nights then update: correct but holds more locks for longer; the conditional UPDATE
  takes the same row locks for exactly one statement.

## Consequences
* Contention on hot room-nights serialises on InnoDB row locks for one statement — measured in BENCHMARK.md (M8).
* The partner API rejects a push below reserved rooms with 409 and raises an `INVENTORY_ABNORMAL` ops alert written
  in its own transaction after the rollback.
