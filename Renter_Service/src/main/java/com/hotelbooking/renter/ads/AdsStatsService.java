package com.hotelbooking.renter.ads;

import com.hotelbooking.common.scheduling.DbLock;
import com.hotelbooking.renter.config.RenterProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.List;

/** City bid statistics (used by bid normalisation and bid suggestions), computed per city from Renter data only. */
@Service
public class AdsStatsService {

    private final JdbcTemplate jdbc;
    private final RenterProperties properties;

    public AdsStatsService(JdbcTemplate jdbc, RenterProperties properties) {
        this.jdbc = jdbc;
        this.properties = properties;
    }

    @Transactional
    public AdsDtos.AuctionStats aggregate(String rawCity) {
        String city = rawCity.trim();
        Instant now = Instant.now();
        List<BigDecimal> bids = jdbc.queryForList("""
                SELECT c.bid_price FROM campaigns c JOIN hotels h ON h.hotel_id = c.hotel_id
                WHERE c.status = 'ACTIVE' AND c.start_time <= ? AND c.end_time >= ? AND LOWER(h.location) = LOWER(?)
                ORDER BY c.bid_price""", BigDecimal.class, Timestamp.from(now), Timestamp.from(now), city);
        Timestamp since = Timestamp.from(now.minus(properties.getAds().getCtrWindow()));
        Long impressions = jdbc.queryForObject("SELECT COUNT(*) FROM ad_impressions WHERE city = ? AND created_at >= ?",
                Long.class, city, since);
        Long clicks = jdbc.queryForObject("SELECT COUNT(*) FROM ad_impressions WHERE city = ? AND created_at >= ? AND clicked_at IS NOT NULL",
                Long.class, city, since);
        double ctr = impressions == null || impressions == 0 ? properties.getAds().getDefaultCtr() : (double) clicks / impressions;

        BigDecimal avg = bids.isEmpty() ? BigDecimal.ZERO
                : bids.stream().reduce(BigDecimal.ZERO, BigDecimal::add).divide(BigDecimal.valueOf(bids.size()), 2, RoundingMode.HALF_UP);
        AdsDtos.AuctionStats stats = new AdsDtos.AuctionStats(city, avg, percentile(bids, 0.5), percentile(bids, 0.75),
                percentile(bids, 0.90), bids.isEmpty() ? 0d : ctr, now);
        jdbc.update("""
                INSERT INTO ads_auction_stats (city, avg_bid, p50_bid, p75_bid, p90_bid, avg_ctr, updated_at)
                VALUES (?, ?, ?, ?, ?, ?, ?) AS new
                ON DUPLICATE KEY UPDATE avg_bid = new.avg_bid, p50_bid = new.p50_bid, p75_bid = new.p75_bid,
                                        p90_bid = new.p90_bid, avg_ctr = new.avg_ctr, updated_at = new.updated_at""",
                city, stats.avgBid(), stats.p50Bid(), stats.p75Bid(), stats.p90Bid(), stats.avgCtr(), Timestamp.from(now));
        return stats;
    }

    /** Original suggestion formula; falls back to the original defaults when the city has no statistics yet. */
    @Transactional(readOnly = true)
    public AdsDtos.BidSuggestionResponse bidSuggestion(String rawCity) {
        List<AdsDtos.AuctionStats> rows = jdbc.query("SELECT * FROM ads_auction_stats WHERE city = ?", (rs, i) ->
                new AdsDtos.AuctionStats(rs.getString("city"), rs.getBigDecimal("avg_bid"), rs.getBigDecimal("p50_bid"),
                        rs.getBigDecimal("p75_bid"), rs.getBigDecimal("p90_bid"), rs.getDouble("avg_ctr"),
                        rs.getTimestamp("updated_at").toInstant()), rawCity.trim());
        AdsDtos.AuctionStats s = rows.isEmpty() || rows.getFirst().p50Bid().signum() == 0
                ? new AdsDtos.AuctionStats(rawCity, BigDecimal.valueOf(3500), BigDecimal.valueOf(3200), BigDecimal.valueOf(4600),
                BigDecimal.valueOf(7400), 0.058, Instant.now())
                : rows.getFirst();
        int impressions = 1200;
        int clicks = Math.max(1, (int) Math.round(impressions * s.avgCtr()));
        return new AdsDtos.BidSuggestionResponse(range(s.avgBid(), 0.91, 1.06), range(s.p75Bid(), 1.00, 1.05),
                range(s.p90Bid(), 0.95, 1.07), impressions, clicks);
    }

    static BigDecimal percentile(List<BigDecimal> sorted, double p) {
        if (sorted.isEmpty()) {
            return BigDecimal.ZERO;
        }
        int idx = (int) Math.ceil(p * sorted.size()) - 1;
        return sorted.get(Math.max(0, Math.min(idx, sorted.size() - 1)));
    }

    private static String range(BigDecimal base, double low, double high) {
        BigDecimal min = base.multiply(BigDecimal.valueOf(low)).setScale(0, RoundingMode.HALF_UP);
        BigDecimal max = base.multiply(BigDecimal.valueOf(high)).setScale(0, RoundingMode.HALF_UP);
        return min.toPlainString() + "-" + max.toPlainString();
    }

    /** Nightly refresh for every city that has an active campaign (single instance via DbLock). */
    @Component
    @ConditionalOnProperty(name = "renter.jobs.enabled", havingValue = "true", matchIfMissing = true)
    static class NightlyStatsJob {
        private static final Logger log = LoggerFactory.getLogger(NightlyStatsJob.class);
        private final AdsStatsService service;
        private final JdbcTemplate jdbc;
        private final DbLock lock;

        NightlyStatsJob(AdsStatsService service, JdbcTemplate jdbc, DbLock lock) {
            this.service = service;
            this.jdbc = jdbc;
            this.lock = lock;
        }

        @Scheduled(cron = "0 30 1 * * *", zone = "${renter.zone:Asia/Ho_Chi_Minh}")
        void run() {
            if (!lock.tryLock("renter.ads-stats", Duration.ofMinutes(10))) {
                return;
            }
            try {
                List<String> cities = jdbc.queryForList("""
                        SELECT DISTINCT h.location FROM campaigns c JOIN hotels h ON h.hotel_id = c.hotel_id
                        WHERE c.status = 'ACTIVE' AND h.location IS NOT NULL""", String.class);
                cities.forEach(service::aggregate);
                log.info("Refreshed ads statistics for {} cities", cities.size());
            } finally {
                lock.unlock("renter.ads-stats");
            }
        }
    }
}
