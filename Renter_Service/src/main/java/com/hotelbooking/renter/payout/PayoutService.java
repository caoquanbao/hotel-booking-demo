package com.hotelbooking.renter.payout;

import com.hotelbooking.common.web.ApiException;
import com.hotelbooking.renter.catalog.Hotels;
import com.hotelbooking.renter.config.RenterProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

/**
 * Partner payouts from the booking read model. A booking is paid out at most once (payout_lines PK = booking_id,
 * invariant 8); amounts are Booking's commission/payout snapshot, never recomputed here (invariant 9). Each hotel's
 * payout is created in its own transaction so one failure does not block the others.
 */
@Service
public class PayoutService {

    private static final Logger log = LoggerFactory.getLogger(PayoutService.class);

    public record RunResult(LocalDate cutoffDate, int payoutsCreated, int linesCreated, int paid) {
    }

    public record Payout(long id, long hotelId, Long ownerUserId, LocalDate cutoffDate, BigDecimal totalAmount, int lineCount,
                         String status, String transferReference, String failureReason, Instant createdAt, Instant paidAt) {
    }

    public record Line(long bookingId, BigDecimal bookingAmount, BigDecimal commissionAmount, BigDecimal hotelNetAmount) {
    }

    public record PayoutDetail(Payout payout, List<Line> lines) {
    }

    private static final RowMapper<Payout> MAPPER = (rs, i) -> new Payout(rs.getLong("id"), rs.getLong("hotel_id"),
            (Long) rs.getObject("owner_user_id", Long.class), rs.getDate("cutoff_date").toLocalDate(), rs.getBigDecimal("total_amount"),
            rs.getInt("line_count"), rs.getString("status"), rs.getString("transfer_reference"), rs.getString("failure_reason"),
            rs.getTimestamp("created_at").toInstant(), rs.getTimestamp("paid_at") == null ? null : rs.getTimestamp("paid_at").toInstant());

    private static final String ELIGIBLE = """
            FROM booking_records b
            WHERE b.status = 'COMPLETED' AND b.check_out <= ?
              AND NOT EXISTS (SELECT 1 FROM payout_lines l WHERE l.booking_id = b.booking_id)""";

    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;
    private final RenterProperties properties;
    private final Hotels hotels;

    public PayoutService(JdbcTemplate jdbc, PlatformTransactionManager txManager, RenterProperties properties, Hotels hotels) {
        this.jdbc = jdbc;
        this.tx = new TransactionTemplate(txManager);
        this.properties = properties;
        this.hotels = hotels;
    }

    /** Original rule: COMPLETED bookings whose check-out is at least {@code delayDays} (7) days before {@code today}. */
    public RunResult run(LocalDate today) {
        LocalDate cutoff = today.minusDays(properties.getPayout().getDelayDays());
        List<Long> hotelIds = jdbc.queryForList("SELECT DISTINCT b.hotel_id " + ELIGIBLE + " ORDER BY b.hotel_id", Long.class,
                Date.valueOf(cutoff));
        int payouts = 0;
        int lines = 0;
        List<Long> created = new ArrayList<>();
        for (Long hotelId : hotelIds) {
            try {
                long[] r = tx.execute(status -> createForHotel(hotelId, cutoff, status));
                if (r != null && r[1] > 0) {
                    payouts++;
                    lines += (int) r[1];
                    created.add(r[0]);
                }
            } catch (DuplicateKeyException ex) {
                log.warn("Payout for hotel {} skipped: a booking was already attached to another payout", hotelId);
            } catch (DataAccessException ex) {
                log.error("Payout for hotel {} failed", hotelId, ex);
            }
        }
        int paid = 0;
        if (properties.getPayout().getTransferMode() == RenterProperties.Payout.TransferMode.SIMULATED) {
            for (Long id : created) {
                if (simulateTransfer(id)) {
                    paid++;
                }
            }
        }
        log.info("Payout run cutoff={} payouts={} lines={} paid={}", cutoff, payouts, lines, paid);
        return new RunResult(cutoff, payouts, lines, paid);
    }

    private long[] createForHotel(long hotelId, LocalDate cutoff, org.springframework.transaction.TransactionStatus status) {
        Long owner = hotels.find(hotelId).map(Hotels.Hotel::ownerUserId).orElse(null);
        GeneratedKeyHolder key = new GeneratedKeyHolder();
        jdbc.update(con -> {
            PreparedStatement ps = con.prepareStatement("""
                    INSERT INTO hotel_payouts (hotel_id, owner_user_id, cutoff_date, total_amount, line_count, status, created_at)
                    VALUES (?, ?, ?, 0, 0, 'PENDING', ?)""", Statement.RETURN_GENERATED_KEYS);
            ps.setLong(1, hotelId);
            ps.setObject(2, owner);
            ps.setDate(3, Date.valueOf(cutoff));
            ps.setTimestamp(4, Timestamp.from(Instant.now()));
            return ps;
        }, key);
        long payoutId = key.getKey().longValue();
        int lines = jdbc.update("""
                INSERT INTO payout_lines (booking_id, payout_id, booking_amount, commission_amount, hotel_net_amount)
                SELECT b.booking_id, ?, b.final_price, b.commission_amount, b.hotel_payout
                """ + ELIGIBLE + " AND b.hotel_id = ?", payoutId, Date.valueOf(cutoff), hotelId);
        if (lines == 0) {
            status.setRollbackOnly();
            return new long[]{payoutId, 0};
        }
        jdbc.update("""
                UPDATE hotel_payouts p SET
                    total_amount = (SELECT SUM(l.hotel_net_amount) FROM payout_lines l WHERE l.payout_id = p.id),
                    line_count   = (SELECT COUNT(*) FROM payout_lines l WHERE l.payout_id = p.id)
                WHERE p.id = ?""", payoutId);
        return new long[]{payoutId, lines};
    }

    /** dev/test only (refused in prod by ProductionSafetyGuard): pretends the bank transfer succeeded. */
    private boolean simulateTransfer(long payoutId) {
        Boolean ok = tx.execute(s -> jdbc.update("UPDATE hotel_payouts SET status = 'PROCESSING' WHERE id = ? AND status = 'PENDING'", payoutId) == 1);
        if (!Boolean.TRUE.equals(ok)) {
            return false;
        }
        return Boolean.TRUE.equals(tx.execute(s -> jdbc.update("""
                UPDATE hotel_payouts SET status = 'PAID', paid_at = ?, transfer_reference = ?
                WHERE id = ? AND status = 'PROCESSING'""", Timestamp.from(Instant.now()), "SIM-" + payoutId, payoutId) == 1));
    }

    // ------------------------------------------------------------------ operator actions (ADMIN)

    @Transactional
    public Payout markPaid(long payoutId, String transferReference) {
        try {
            int updated = jdbc.update("""
                    UPDATE hotel_payouts SET status = 'PAID', paid_at = ?, transfer_reference = ?, failure_reason = NULL
                    WHERE id = ? AND status IN ('PENDING', 'PROCESSING')""", Timestamp.from(Instant.now()), transferReference, payoutId);
            return afterTransition(payoutId, updated, "Only a pending or processing payout can be marked paid");
        } catch (DuplicateKeyException ex) {
            throw ApiException.conflict("TRANSFER_REFERENCE_USED", "This transfer reference is already recorded on another payout");
        }
    }

    @Transactional
    public Payout markFailed(long payoutId, String reason) {
        int updated = jdbc.update("UPDATE hotel_payouts SET status = 'FAILED', failure_reason = ? WHERE id = ? AND status IN ('PENDING', 'PROCESSING')",
                reason, payoutId);
        return afterTransition(payoutId, updated, "Only a pending or processing payout can be marked failed");
    }

    /** A failed transfer is retried with the same lines (they stay attached, so nothing can be paid twice). */
    @Transactional
    public Payout retry(long payoutId) {
        int updated = jdbc.update("UPDATE hotel_payouts SET status = 'PENDING' WHERE id = ? AND status = 'FAILED'", payoutId);
        return afterTransition(payoutId, updated, "Only a failed payout can be retried");
    }

    private Payout afterTransition(long payoutId, int updated, String conflictMessage) {
        Payout payout = find(payoutId);
        if (updated == 0) {
            throw ApiException.conflict("INVALID_PAYOUT_STATE", conflictMessage);
        }
        return payout;
    }

    // ------------------------------------------------------------------ queries

    @Transactional(readOnly = true)
    public List<Payout> forHotel(long hotelId) {
        hotels.requireOwned(hotelId);
        return jdbc.query("SELECT * FROM hotel_payouts WHERE hotel_id = ? ORDER BY created_at DESC, id DESC LIMIT 100", MAPPER, hotelId);
    }

    @Transactional(readOnly = true)
    public PayoutDetail detail(long payoutId) {
        Payout payout = find(payoutId);
        Hotels.requireOwner(hotels.find(payout.hotelId()).map(Hotels.Hotel::ownerUserId).orElse(payout.ownerUserId()));
        List<Line> lines = jdbc.query("""
                SELECT booking_id, booking_amount, commission_amount, hotel_net_amount FROM payout_lines
                WHERE payout_id = ? ORDER BY booking_id""",
                (rs, i) -> new Line(rs.getLong(1), rs.getBigDecimal(2), rs.getBigDecimal(3), rs.getBigDecimal(4)), payoutId);
        return new PayoutDetail(payout, lines);
    }

    private Payout find(long id) {
        return jdbc.query("SELECT * FROM hotel_payouts WHERE id = ?", MAPPER, id).stream().findFirst()
                .orElseThrow(() -> ApiException.notFound("PAYOUT_NOT_FOUND", "Payout not found"));
    }
}
