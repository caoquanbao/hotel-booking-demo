package com.hotelbooking.renter.ads;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Instant;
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

    private final JdbcTemplate jdbc;

    public Wallets(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void open(long campaignId, BigDecimal initialFunding, String reference) {
        Timestamp now = Timestamp.from(Instant.now());
        jdbc.update("INSERT INTO campaign_wallets (campaign_id, balance, spent_total, updated_at) VALUES (?, ?, 0, ?)",
                campaignId, initialFunding, now);
        ledger(campaignId, FUND, initialFunding, initialFunding, reference, now);
    }

    /** @return false when the balance is insufficient (nothing changed) */
    @Transactional(propagation = Propagation.MANDATORY)
    public boolean charge(long campaignId, BigDecimal amount, String reference) {
        if (amount.signum() <= 0) {
            throw new IllegalArgumentException("charge amount must be positive");
        }
        Timestamp now = Timestamp.from(Instant.now());
        int updated = jdbc.update("""
                UPDATE campaign_wallets SET balance = balance - ?, spent_total = spent_total + ?, updated_at = ?
                WHERE campaign_id = ? AND balance >= ?""", amount, amount, now, campaignId, amount);
        if (updated == 0) {
            return false;
        }
        // the row is locked by our UPDATE until commit, so this read is consistent with the change
        BigDecimal after = jdbc.queryForObject("SELECT balance FROM campaign_wallets WHERE campaign_id = ?", BigDecimal.class, campaignId);
        ledger(campaignId, CLICK_CHARGE, amount.negate(), after, reference, now);
        return true;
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
