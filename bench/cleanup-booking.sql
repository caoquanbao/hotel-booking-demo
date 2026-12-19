-- Removes the synthetic benchmark rows (ids above the dev seed) from booking_db. LOCAL BENCHMARKS ONLY.
SET FOREIGN_KEY_CHECKS = 0;
DELETE r FROM refunds r JOIN bookings b ON b.id = r.booking_id WHERE b.room_type_id >= 1000000;
DELETE p FROM payments p JOIN bookings b ON b.id = p.booking_id WHERE b.room_type_id >= 1000000;
DELETE FROM bookings WHERE room_type_id >= 1000000;
DELETE FROM room_inventory WHERE room_type_id >= 1000000;
DELETE FROM room_types WHERE id >= 1000000;
DELETE FROM hotels WHERE id > 100000;
SET FOREIGN_KEY_CHECKS = 1;
