package com.hotelbooking.booking.refund;

import com.hotelbooking.booking.config.BookingProperties;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Comparator;

/**
 * Pure refund calculation. Amounts are rounded DOWN to the payment's scale, so the refund can never exceed what was
 * paid and {@code refund + retained == paid} always holds.
 */
@Component
public class RefundPolicy {

    public enum Reason { CUSTOMER_CANCELLATION, PAID_AFTER_EXPIRY, BOOKING_UNAVAILABLE }

    public record Decision(Reason reason, int percent, BigDecimal paid, BigDecimal refund, BigDecimal retained,
                           String rule, Long minutesBeforeCheckIn) {
        public boolean refundable() {
            return refund.signum() > 0;
        }
    }

    private final RefundPolicyProperties policy;
    private final BookingProperties booking;

    public RefundPolicy(RefundPolicyProperties policy, BookingProperties booking) {
        this.policy = policy;
        this.booking = booking;
    }

    /** Instant the stay starts for policy purposes (check-in date at the configured local check-in time). */
    public Instant checkInInstant(LocalDate checkIn) {
        return checkIn.atTime(policy.getCheckInTime()).atZone(booking.getZone()).toInstant();
    }

    /** Refund for a customer cancelling a paid booking at {@code now}. */
    public Decision forCancellation(BigDecimal paid, LocalDate checkIn, Instant now) {
        Duration before = Duration.between(now, checkInInstant(checkIn));
        long minutes = before.toMinutes();
        if (before.isNegative()) {
            return decide(Reason.CUSTOMER_CANCELLATION, policy.getDefaultPercent(), paid, "after-check-in", minutes);
        }
        return policy.getTiers().stream()
                .filter(t -> before.compareTo(Duration.ofHours(t.getMinHoursBefore())) >= 0)
                .max(Comparator.comparingInt(RefundPolicyProperties.Tier::getMinHoursBefore))
                .map(t -> decide(Reason.CUSTOMER_CANCELLATION, t.getPercent(), paid, ">=" + t.getMinHoursBefore() + "h", minutes))
                .orElseGet(() -> decide(Reason.CUSTOMER_CANCELLATION, policy.getDefaultPercent(), paid, "below-smallest-tier", minutes));
    }

    /** Refund for money received for a booking that can no longer be provided. */
    public Decision forUnfulfilled(BigDecimal paid, Reason reason) {
        if (reason == Reason.CUSTOMER_CANCELLATION) {
            throw new IllegalArgumentException("use forCancellation for customer cancellations");
        }
        return decide(reason, policy.getUnfulfilledPercent(), paid, "unfulfilled", null);
    }

    private static Decision decide(Reason reason, int percent, BigDecimal paid, String rule, Long minutes) {
        if (paid.signum() < 0 || percent < 0 || percent > 100) {
            throw new IllegalArgumentException("invalid refund input");
        }
        BigDecimal refund = paid.multiply(BigDecimal.valueOf(percent))
                .divide(BigDecimal.valueOf(100), paid.scale(), RoundingMode.DOWN);
        return new Decision(reason, percent, paid, refund, paid.subtract(refund), rule + ":" + percent + "%", minutes);
    }
}
