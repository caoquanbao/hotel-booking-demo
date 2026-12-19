-- The auction filters hotels by LOWER(location) = LOWER(?) (case-insensitive exact city match, original semantics).
-- The plain idx_hotels_location cannot serve that expression, so every auction scanned all funded campaigns; with
-- 20k campaigns this cost ~31 ms of MySQL time per auction (BENCHMARK.md §4). A functional index matches the
-- expression exactly and lets the plan start from the city's hotels.
CREATE INDEX idx_hotels_location_lower ON hotels ((LOWER(location)));
