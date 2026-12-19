-- Removes the synthetic benchmark hotels, campaigns, wallets and impressions from renter_db. LOCAL BENCHMARKS ONLY.
SET FOREIGN_KEY_CHECKS = 0;
DELETE i FROM ad_impressions i JOIN campaigns c ON c.id = i.campaign_id WHERE c.hotel_id > 100000;
DELETE w FROM campaign_wallets w JOIN campaigns c ON c.id = w.campaign_id WHERE c.hotel_id > 100000;
DELETE FROM campaigns WHERE hotel_id > 100000;
DELETE FROM hotels WHERE hotel_id > 100000;
SET FOREIGN_KEY_CHECKS = 1;
