package com.hotelbooking.booking.refund;

import com.hotelbooking.booking.payment.Payment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

/**
 * Audit trail of refund decisions, written in the same transaction as the payment/booking transition that caused it.
 * {@code uk_refunds_payment} guarantees at most one decision per payment.
 */
@Component
public class RefundLedger {

    public record RefundView(long paymentId, long bookingId, BigDecimal paidAmount, int refundPercent, BigDecimal refundAmount,
                             BigDecimal retainedAmount, String currency, String reasonCode, String policyRule,
                             Long minutesBeforeCheckIn, String status, String detail, Instant createdAt) {
    }

    private final JdbcTemplate jdbc;

    public RefundLedger(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void record(Payment payment, RefundPolicy.Decision d, String detail) {
        jdbc.update("""
                INSERT INTO refunds (payment_id, booking_id, paid_amount, refund_percent, refund_amount, retained_amount, currency,
                                     reason_code, policy_rule, minutes_before_check_in, status, detail)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""",
                payment.getId(), payment.getBookingId(), d.paid(), d.percent(), d.refund(), d.retained(), payment.getCurrency(),
                d.reason().name(), d.rule(), d.minutesBeforeCheckIn(), d.refundable() ? "PENDING" : "NOT_REFUNDABLE",
                detail == null ? null : detail.substring(0, Math.min(detail.length(), 255)));
    }

    public Optional<RefundView> forBooking(long bookingId) {
        return query("WHERE booking_id = ?", bookingId).stream().findFirst();
    }

    public List<RefundView> byStatus(String status, int limit) {
        return query("WHERE status = ? ORDER BY id DESC LIMIT ?", status, limit);
    }

    private List<RefundView> query(String where, Object... args) {
        return jdbc.query("""
                SELECT payment_id, booking_id, paid_amount, refund_percent, refund_amount, retained_amount, currency, reason_code,
                       policy_rule, minutes_before_check_in, status, detail, created_at FROM refunds""" + " " + where,
                (rs, i) -> new RefundView(rs.getLong(1), rs.getLong(2), rs.getBigDecimal(3), rs.getInt(4), rs.getBigDecimal(5),
                        rs.getBigDecimal(6), rs.getString(7), rs.getString(8), rs.getString(9),
                        rs.getObject(10) == null ? null : rs.getLong(10), rs.getString(11), rs.getString(12),
                        rs.getTimestamp(13).toInstant()), args);
    }
}
