package com.hotelbooking.renter.ads;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.sql.Date;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;

/**
 * Campaign wallet. The database row is the only source of truth: a charge is one conditional UPDATE
 * ({@code balance >= amount}, so the balance can never go negative even under concurrent clicks) plus exactly one
 * ledger row with a unique reference, in the caller's transaction (invariant 7).
 */
@Component
public class Wallets {

    public static final String FUND = "FUND";
    public static final String CLICK_CHARGE = "CLICK_CHARGE";

    public record Balance(BigDecimal balance, BigDecimal spentTotal) {
    }

    /** Result of a charge attempt; nothing changed unless {@link #CHARGED}. */
    public enum ChargeResult { CHARGED, INSUFFICIENT_BALANCE, DAILY_BUDGET_EXHAUSTED }

    private final JdbcTemplate jdbc;
    private final Clock clock;
    private final ZoneId zone;

    public Wallets(JdbcTemplate jdbc, Clock clock, com.hotelbooking.renter.config.RenterProperties properties) {
        this.jdbc = jdbc;
        this.clock = clock;
        this.zone = properties.getZone();
    }

    /** Business day used for the daily budget. */
    public LocalDate today() {
        return LocalDate.now(clock.withZone(zone));
    }

    /** Amount already spent by the campaign on the given business day. */
    public BigDecimal spentOn(long campaignId, LocalDate day) {
        return jdbc.query("SELECT spent FROM campaign_daily_spend WHERE campaign_id = ? AND spend_date = ?",
                (rs, i) -> rs.getBigDecimal(1), campaignId, Date.valueOf(day)).stream().findFirst().orElse(BigDecimal.ZERO);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void open(long campaignId, BigDecimal initialFunding, String reference) {
        Timestamp now = Timestamp.from(clock.instant());
        jdbc.update("INSERT INTO campaign_wallets (campaign_id, balance, spent_total, updated_at) VALUES (?, ?, 0, ?)",
                campaignId, initialFunding, now);
        ledger(campaignId, FUND, initialFunding, initialFunding, reference, now);
    }

    /**
     * Charges a click against both limits in the caller's transaction: today's spend may not exceed {@code dailyBudget}
     * (conditional UPDATE on the day row) and the wallet may not go negative (conditional UPDATE on the balance). Both
     * rows stay locked until commit, so concurrent clicks, several instances and clicks on either side of midnight are
     * serialised per campaign and day. Nothing is changed unless the result is {@link ChargeResult#CHARGED}.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public ChargeResult charge(long campaignId, BigDecimal amount, BigDecimal dailyBudget, String reference) {
        if (amount.signum() <= 0) {
            throw new IllegalArgumentException("charge amount must be positive");
        }
        Instant nowInstant = clock.instant();
        Timestamp now = Timestamp.from(nowInstant);
        Date day = Date.valueOf(LocalDate.ofInstant(nowInstant, zone));
        // Lock the wallet row first: every charge of a campaign queues here, so the day row below is never touched by
        // two transactions at once (INSERT IGNORE + UPDATE on a fresh day row deadlocks otherwise: shared then exclusive lock).
        List<BigDecimal> locked = jdbc.query("SELECT balance FROM campaign_wallets WHERE campaign_id = ? FOR UPDATE",
                (rs, i) -> rs.getBigDecimal(1), campaignId);
        if (locked.isEmpty() || locked.get(0).compareTo(amount) < 0) {
            return ChargeResult.INSUFFICIENT_BALANCE;
        }
        jdbc.update("INSERT IGNORE INTO campaign_daily_spend (campaign_id, spend_date, spent) VALUES (?, ?, 0)", campaignId, day);
        int withinDaily = jdbc.update("""
                UPDATE campaign_daily_spend SET spent = spent + ?
                WHERE campaign_id = ? AND spend_date = ? AND spent + ? <= ?""", amount, campaignId, day, amount, dailyBudget);
        if (withinDaily == 0) {
            return ChargeResult.DAILY_BUDGET_EXHAUSTED;
        }
        int updated = jdbc.update("""
                UPDATE campaign_wallets SET balance = balance - ?, spent_total = spent_total + ?, updated_at = ?
                WHERE campaign_id = ? AND balance >= ?""", amount, amount, now, campaignId, amount);
        if (updated == 0) {
            // cannot happen while the wallet row is locked, kept as a guard; undo the daily reservation
            jdbc.update("UPDATE campaign_daily_spend SET spent = spent - ? WHERE campaign_id = ? AND spend_date = ?",
                    amount, campaignId, day);
            return ChargeResult.INSUFFICIENT_BALANCE;
        }
        // the row is locked by our UPDATE until commit, so this read is consistent with the change
        BigDecimal after = jdbc.queryForObject("SELECT balance FROM campaign_wallets WHERE campaign_id = ?", BigDecimal.class, campaignId);
        ledger(campaignId, CLICK_CHARGE, amount.negate(), after, reference, now);
        return ChargeResult.CHARGED;
    }

    public Optional<Balance> balance(long campaignId) {
        return jdbc.query("SELECT balance, spent_total FROM campaign_wallets WHERE campaign_id = ?",
                (rs, i) -> new Balance(rs.getBigDecimal(1), rs.getBigDecimal(2)), campaignId).stream().findFirst();
    }

    public List<AdsDtos.LedgerEntry> ledger(long campaignId, int limit) {
        return jdbc.query("""
                SELECT entry_type, amount, balance_after, reference, created_at FROM wallet_ledger
                WHERE campaign_id = ? ORDER BY id DESC LIMIT ?""",
                (rs, i) -> new AdsDtos.LedgerEntry(rs.getString(1), rs.getBigDecimal(2), rs.getBigDecimal(3), rs.getString(4),
                        rs.getTimestamp(5).toInstant()), campaignId, limit);
    }

    private void ledger(long campaignId, String type, BigDecimal amount, BigDecimal balanceAfter, String reference, Timestamp now) {
        jdbc.update("""
                INSERT INTO wallet_ledger (campaign_id, entry_type, amount, balance_after, reference, created_at)
                VALUES (?, ?, ?, ?, ?, ?)""", campaignId, type, amount, balanceAfter, reference, now);
    }
}
