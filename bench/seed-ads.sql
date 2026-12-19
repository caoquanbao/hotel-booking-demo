-- Synthetic ads dataset for renter_db (LOCAL BENCHMARKS ONLY). Mirrors the bench hotels of seed-dataset.sql into
-- Renter's hotel read model and gives them active, funded campaigns.
-- Parameters (set before sourcing): SET @hotels = 10000, @campaigns_per_hotel = 2;
SET SESSION cte_max_recursion_depth = 10000000;

INSERT INTO hotels (hotel_id, external_code, owner_user_id, name, location, rating, review_count, updated_at)
WITH RECURSIVE seq (n) AS (SELECT 1 UNION ALL SELECT n + 1 FROM seq WHERE n < @hotels)
SELECT 100000 + n, CONCAT('BENCH-H-', n), 800000 + n % 2000, CONCAT('Bench Hotel ', n),
       ELT(1 + n % 10, 'Hanoi', 'HCM', 'Da Nang', 'Hue', 'Nha Trang', 'Hoi An', 'Da Lat', 'Can Tho', 'Hai Phong', 'Vung Tau'),
       2.5 + (n % 25) / 10, n % 200, UTC_TIMESTAMP(3)
  FROM seq;

INSERT INTO campaigns (hotel_id, owner_user_id, bid_price, daily_budget, total_budget, start_time, end_time, status, created_at)
WITH RECURSIVE seq (n) AS (SELECT 0 UNION ALL SELECT n + 1 FROM seq WHERE n < @hotels * @campaigns_per_hotel - 1)
SELECT 100001 + n % @hotels, 800000 + (n % @hotels + 1) % 2000, 1000 + (n * 7919) % 19000, 100000000, 1000000000,
       UTC_TIMESTAMP(3) - INTERVAL 1 DAY, UTC_TIMESTAMP(3) + INTERVAL 30 DAY, 'ACTIVE', UTC_TIMESTAMP(3)
  FROM seq;

INSERT INTO campaign_wallets (campaign_id, balance, spent_total, updated_at)
SELECT c.id, 1000000000, 0, UTC_TIMESTAMP(3) FROM campaigns c
  LEFT JOIN campaign_wallets w ON w.campaign_id = c.id
 WHERE w.campaign_id IS NULL AND c.hotel_id > 100000;

ANALYZE TABLE hotels, campaigns, campaign_wallets;
