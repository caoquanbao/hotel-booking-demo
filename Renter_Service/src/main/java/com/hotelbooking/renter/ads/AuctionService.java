package com.hotelbooking.renter.ads;

import com.hotelbooking.renter.config.RenterProperties;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Server-side sponsored-listing auction for a city. Everything that decides rank or price is read from Renter's own
 * data: campaign bids, wallet balances and the hotel rating read model. Client-supplied trust scores are ignored.
 * Each served slot is stored as an impression whose id is the single-use token the client presents on click.
 */
@Service
public class AuctionService {

    record Candidate(long campaignId, long hotelId, BigDecimal bid, BigDecimal effectiveBid, double quality, double adRank) {
    }

    private final JdbcTemplate jdbc;
    private final RenterProperties properties;
    private final MeterRegistry meters;
    private final java.time.Clock clock;

    public AuctionService(JdbcTemplate jdbc, RenterProperties properties, MeterRegistry meters, java.time.Clock clock) {
        this.jdbc = jdbc;
        this.properties = properties;
        this.meters = meters;
        this.clock = clock;
    }

    @Transactional
    public List<AdsDtos.AuctionResultItem> run(AdsDtos.RunAuctionRequest request) {
        RenterProperties.Ads cfg = properties.getAds();
        int topN = request.topN() == null || request.topN() <= 0 ? cfg.getDefaultTopN() : Math.min(request.topN(), cfg.getMaxTopN());
        String city = request.city().trim();
        Instant now = clock.instant();
        double median = medianBid(city, cfg);
        BigDecimal floor = cfg.getFloorPrice();

        List<Candidate> ranked = rank(candidates(city, now, restriction(request)), median, cfg);

        // diversity rule: at most one ad per hotel
        List<Candidate> winners = new ArrayList<>();
        Set<Long> hotels = new HashSet<>();
        for (Candidate c : ranked) {
            if (winners.size() >= topN) {
                break;
            }
            if (hotels.add(c.hotelId())) {
                winners.add(c);
            }
        }

        List<AdsDtos.AuctionResultItem> result = new ArrayList<>();
        Timestamp created = Timestamp.from(now);
        Timestamp expires = Timestamp.from(now.plus(cfg.getImpressionTtl()));
        for (int i = 0; i < winners.size(); i++) {
            Candidate w = winners.get(i);
            double nextAdRank = i + 1 < winners.size() ? winners.get(i + 1).adRank() : 0d;
            BigDecimal price = AuctionPricing.clickPrice(nextAdRank, w.quality(), w.effectiveBid(), median, cfg.getSigmoidK(), floor);
            String impressionId = UUID.randomUUID().toString();
            jdbc.update("""
                    INSERT INTO ad_impressions (id, campaign_id, hotel_id, city, slot, ad_rank, click_price, created_at, expires_at)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)""",
                    impressionId, w.campaignId(), w.hotelId(), city, i + 1, w.adRank(), price, created, expires);
            result.add(new AdsDtos.AuctionResultItem(impressionId, w.campaignId(), w.hotelId(), i + 1, w.adRank(), price));
        }
        meters.counter("ads.auction.runs").increment();
        meters.counter("ads.impressions").increment(result.size());
        return result;
    }

    static List<Candidate> rank(List<Candidate> raw, double median, RenterProperties.Ads cfg) {
        return raw.stream()
                .map(c -> new Candidate(c.campaignId(), c.hotelId(), c.bid(), c.effectiveBid(), c.quality(),
                        AuctionPricing.normBid(c.effectiveBid().doubleValue(), median, cfg.getSigmoidK()) * c.quality()))
                .sorted(Comparator.comparingDouble(Candidate::adRank).reversed()
                        .thenComparing(Candidate::effectiveBid, Comparator.reverseOrder())
                        .thenComparingLong(Candidate::campaignId))
                .toList();
    }

    private List<Candidate> candidates(String city, Instant now, Set<Long> restriction) {
        if (restriction != null && restriction.isEmpty()) {
            return List.of();
        }
        RenterProperties.Ads cfg = properties.getAds();
        String sql = """
                SELECT c.id, c.hotel_id, c.bid_price, w.balance, h.rating, h.review_count,
                       c.daily_budget - COALESCE(d.spent, 0) AS daily_remaining
                FROM campaigns c
                JOIN campaign_wallets w ON w.campaign_id = c.id
                JOIN hotels h ON h.hotel_id = c.hotel_id
                LEFT JOIN campaign_daily_spend d ON d.campaign_id = c.id AND d.spend_date = ?
                WHERE c.status = 'ACTIVE' AND c.start_time <= ? AND c.end_time >= ?
                  AND LOWER(h.location) = LOWER(?) AND w.balance >= ?
                  AND c.daily_budget - COALESCE(d.spent, 0) >= ?""";
        java.sql.Date today = java.sql.Date.valueOf(java.time.LocalDate.ofInstant(now, properties.getZone()));
        List<Object> args = new ArrayList<>(List.of(today, Timestamp.from(now), Timestamp.from(now), city, cfg.getFloorPrice(),
                cfg.getFloorPrice()));
        if (restriction != null) {
            sql += " AND c.id IN (" + String.join(",", Collections.nCopies(restriction.size(), "?")) + ")";
            args.addAll(restriction);
        }
        return jdbc.query(sql, (rs, i) -> {
            BigDecimal bid = rs.getBigDecimal(3);
            BigDecimal balance = rs.getBigDecimal(4);
            // a campaign competes with what it can still pay today: price is never above min(bid, balance, daily remaining)
            BigDecimal effective = bid.min(balance).min(rs.getBigDecimal(7));
            return new Candidate(rs.getLong(1), rs.getLong(2), bid, effective,
                    AuctionPricing.quality(rs.getDouble(5), rs.getInt(6), cfg.getUnratedHotelRating()), 0d);
        }, args.toArray());
    }

    private static Set<Long> restriction(AdsDtos.RunAuctionRequest request) {
        if (request.candidateCampaigns() == null || request.candidateCampaigns().isEmpty()) {
            return null;
        }
        return request.candidateCampaigns().stream().map(AdsDtos.AuctionCandidateInput::campaignId).collect(Collectors.toSet());
    }

    private double medianBid(String city, RenterProperties.Ads cfg) {
        List<BigDecimal> p50 = jdbc.queryForList("SELECT p50_bid FROM ads_auction_stats WHERE city = ?", BigDecimal.class, city);
        return p50.isEmpty() || p50.getFirst().signum() <= 0 ? cfg.getDefaultMedianBid() : p50.getFirst().doubleValue();
    }
}
