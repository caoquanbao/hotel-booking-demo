-- Synthetic benchmark dataset for booking_db (LOCAL BENCHMARKS ONLY: never run against a real database).
-- Parameters (set before sourcing):  SET @hotels = 1000, @room_types = 10, @days = 60, @bookings = 100000;
-- Hotels get ids from 100000 upwards so they never collide with the dev seed; 10 cities, round robin.
-- Bookings are historical COMPLETED/CONFIRMED rows (they feed the popularity signal of the ranking) and do not
-- reserve inventory: they exist to make the search query work against a realistic bookings table.
SET SESSION cte_max_recursion_depth = 10000000;

INSERT INTO hotels (id, external_code, owner_user_id, name, location, latitude, longitude)
WITH RECURSIVE seq (n) AS (SELECT 1 UNION ALL SELECT n + 1 FROM seq WHERE n < @hotels)
SELECT 100000 + n, CONCAT('BENCH-H-', n), NULL, CONCAT('Bench Hotel ', n),
       ELT(1 + n % 10, 'Hanoi', 'HCM', 'Da Nang', 'Hue', 'Nha Trang', 'Hoi An', 'Da Lat', 'Can Tho', 'Hai Phong', 'Vung Tau'),
       10 + (n % 1200) / 100, 105 + (n % 300) / 100
  FROM seq;

INSERT INTO room_types (id, hotel_id, external_code, name, base_price_per_night)
WITH RECURSIVE seq (n) AS (SELECT 0 UNION ALL SELECT n + 1 FROM seq WHERE n < @hotels * @room_types - 1)
SELECT 1000000 + n, 100001 + n DIV @room_types, CONCAT('BENCH-RT-', n), CONCAT('Room type ', n % @room_types),
       400000 + (n * 7919) % 2000000
  FROM seq;

INSERT INTO room_inventory (room_type_id, stay_date, total_rooms, reserved_rooms)
WITH RECURSIVE d (k) AS (SELECT 0 UNION ALL SELECT k + 1 FROM d WHERE k < @days - 1)
SELECT rt.id, DATE_ADD(UTC_DATE(), INTERVAL d.k DAY), 5 + rt.id % 10, rt.id % 5
  FROM room_types rt CROSS JOIN d
 WHERE rt.id >= 1000000;

INSERT INTO bookings (user_id, hotel_id, room_type_id, check_in, check_out, nights, rooms, guest_count, base_price,
                      promotion_discount, tier_discount, final_price, commission_amount, hotel_payout, status,
                      customer_email, hold_expires_at, confirmed_at, completed_at)
WITH RECURSIVE seq (n) AS (SELECT 0 UNION ALL SELECT n + 1 FROM seq WHERE n < @bookings - 1)
SELECT 900000 + n % 5000,
       100001 + (n * 2654435761) % @hotels,
       1000000 + ((n * 2654435761) % @hotels) * @room_types + n % @room_types,
       DATE_SUB(UTC_DATE(), INTERVAL 30 + n % 300 DAY), DATE_SUB(UTC_DATE(), INTERVAL 28 + n % 300 DAY), 2, 1, 2,
       2000000, 0, 0, 2000000, 600000, 1400000,
       IF(n % 4 = 0, 'CONFIRMED', 'COMPLETED'),
       'bench@example.invalid', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3), IF(n % 4 = 0, NULL, UTC_TIMESTAMP(3))
  FROM seq;

ANALYZE TABLE hotels, room_types, room_inventory, bookings;
