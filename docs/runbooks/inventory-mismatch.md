# Inventory release mismatch

**Alert:** `InventoryReleaseMismatch` (`booking_inventory_release_mismatch_total` increased).

Releasing a booking's inventory decrements `reserved_rooms` for each night with a conditional UPDATE
(`reserved_rooms >= rooms`). The counter increases when fewer rows were updated than nights in the booking, which means
the inventory rows no longer match what the booking reserved (for example a manual edit or a partner sync that lowered
`total_rooms`/`reserved_rooms`). The release itself is guarded by a conditional state transition, so it never runs twice
for the same booking (invariant 3) and `reserved_rooms` can never go negative (DB CHECK, invariant 1).

1. Find the `Inventory release mismatch` line in the Booking logs: it names the room type, the date range, the rooms,
   and how many rows were updated versus nights. Its correlation id leads to the request or job that released the booking.
2. Compare (read only):
   ```sql
   SELECT id, status, check_in, check_out, rooms FROM bookings WHERE room_type_id = ? AND check_in = ? AND check_out = ?;
   SELECT stay_date, total_rooms, reserved_rooms FROM room_inventory
   WHERE room_type_id = ? AND stay_date >= ? AND stay_date < ? ORDER BY stay_date;
   ```
3. Check partner inventory syncs for that room type and dates (`/api/v1/partners/inventory/sync` in the access logs).
4. Correct counts only with a reviewed SQL change in a transaction, keeping `0 <= reserved_rooms <= total_rooms`, and
   record what was changed and why. Never edit inventory to make the alert go away without finding the cause.
