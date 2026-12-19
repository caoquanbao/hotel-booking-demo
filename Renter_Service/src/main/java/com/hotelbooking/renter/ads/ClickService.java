package com.hotelbooking.renter.ads;

import com.hotelbooking.common.web.ApiException;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;

/**
 * Redeems an impression token. The conditional UPDATE on {@code clicked_at IS NULL} lets exactly one request win per
 * impression, so a click is charged at most once even when the same token is replayed concurrently; the price is the
 * one fixed by the auction, never a client value.
 */
@Service
public class ClickService {

    record Impression(String id, long campaignId, long hotelId, BigDecimal clickPrice, Instant expiresAt, Instant clickedAt) {
    }

    private final JdbcTemplate jdbc;
    private final Wallets wallets;
    private final MeterRegistry meters;
    private final java.time.Clock clock;

    public ClickService(JdbcTemplate jdbc, Wallets wallets, MeterRegistry meters, java.time.Clock clock) {
        this.jdbc = jdbc;
        this.wallets = wallets;
        this.meters = meters;
        this.clock = clock;
    }

    @Transactional
    public AdsDtos.ClickResult click(String impressionId) {
        Instant now = clock.instant();
        int won = jdbc.update("UPDATE ad_impressions SET clicked_at = ? WHERE id = ? AND clicked_at IS NULL AND expires_at > ?",
                Timestamp.from(now), impressionId, Timestamp.from(now));
        Impression impression = find(impressionId);
        if (won == 0) {
            if (impression == null) {
                throw ApiException.notFound("IMPRESSION_NOT_FOUND", "Unknown impression");
            }
            if (impression.clickedAt() != null) {
                meters.counter("ads.clicks", "result", "duplicate").increment();
                return new AdsDtos.ClickResult(impressionId, impression.campaignId(), false, BigDecimal.ZERO, true);
            }
            throw new ApiException(HttpStatus.GONE, "IMPRESSION_EXPIRED", "The ad impression has expired");
        }
        BigDecimal dailyBudget = jdbc.queryForObject("SELECT daily_budget FROM campaigns WHERE id = ?", BigDecimal.class,
                impression.campaignId());
        Wallets.ChargeResult result = wallets.charge(impression.campaignId(), impression.clickPrice(), dailyBudget, "click:" + impressionId);
        boolean charged = result == Wallets.ChargeResult.CHARGED;
        BigDecimal amount = charged ? impression.clickPrice() : BigDecimal.ZERO;
        jdbc.update("""
                INSERT INTO ads_click_log (impression_id, campaign_id, hotel_id, user_id, click_time, price_charged, charged)
                VALUES (?, ?, ?, ?, ?, ?, ?)""",
                impressionId, impression.campaignId(), impression.hotelId(), currentUserIdOrNull(), Timestamp.from(now), amount, charged);
        meters.counter("ads.clicks", "result", result.name().toLowerCase()).increment();
        return new AdsDtos.ClickResult(impressionId, impression.campaignId(), charged, amount, false);
    }

    private Impression find(String id) {
        List<Impression> rows = jdbc.query("""
                SELECT id, campaign_id, hotel_id, click_price, expires_at, clicked_at FROM ad_impressions WHERE id = ?""",
                (rs, i) -> new Impression(rs.getString(1), rs.getLong(2), rs.getLong(3), rs.getBigDecimal(4),
                        rs.getTimestamp(5).toInstant(), rs.getTimestamp(6) == null ? null : rs.getTimestamp(6).toInstant()), id);
        return rows.isEmpty() ? null : rows.getFirst();
    }

    private static Long currentUserIdOrNull() {
        if (SecurityContextHolder.getContext().getAuthentication() instanceof JwtAuthenticationToken token) {
            try {
                return Long.parseLong(token.getToken().getSubject());
            } catch (NumberFormatException ignored) {
                return null;
            }
        }
        return null;
    }
}
