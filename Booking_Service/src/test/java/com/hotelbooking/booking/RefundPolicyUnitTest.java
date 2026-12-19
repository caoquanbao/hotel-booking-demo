package com.hotelbooking.booking;

import com.hotelbooking.booking.config.BookingProperties;
import com.hotelbooking.booking.refund.RefundPolicy;
import com.hotelbooking.booking.refund.RefundPolicy.Decision;
import com.hotelbooking.booking.refund.RefundPolicyProperties;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Boundaries of the demo refund policy and its configurability (owner decision 2026-12-19, ADR-0011). */
class RefundPolicyUnitTest {

    private static final LocalDate CHECK_IN = LocalDate.of(2027, 1, 10);
    private static final BigDecimal PAID = new BigDecimal("1200000.00");

    private final RefundPolicy policy = new RefundPolicy(new RefundPolicyProperties(), new BookingProperties());
    // 2027-01-10 14:00 in Asia/Ho_Chi_Minh (UTC+7)
    private final Instant checkIn = Instant.parse("2027-01-10T07:00:00Z");

    private Decision at(Duration beforeCheckIn) {
        return policy.forCancellation(PAID, CHECK_IN, checkIn.minus(beforeCheckIn));
    }

    @Test
    void checkInIsHotelLocalCheckInTime() {
        assertThat(policy.checkInInstant(CHECK_IN)).isEqualTo(checkIn);
    }

    @Test
    void demoTiersAtTheirExactBoundaries() {
        assertThat(at(Duration.ofDays(10)).percent()).isEqualTo(100);
        assertThat(at(Duration.ofHours(48)).percent()).as("exactly 48h is 'at least 48h'").isEqualTo(100);
        assertThat(at(Duration.ofHours(48).minusSeconds(1)).percent()).isEqualTo(50);
        assertThat(at(Duration.ofHours(24)).percent()).as("exactly 24h is in the 24-48h tier").isEqualTo(50);
        assertThat(at(Duration.ofHours(24).minusSeconds(1)).percent()).isZero();
        assertThat(at(Duration.ZERO).percent()).as("at check-in: below 24h").isZero();
        assertThat(at(Duration.ofHours(-5)).percent()).as("after check-in").isZero();
        assertThat(at(Duration.ofHours(-5)).rule()).isEqualTo("after-check-in:0%");
        assertThat(at(Duration.ofHours(30)).rule()).isEqualTo(">=24h:50%");
        assertThat(at(Duration.ofHours(30)).minutesBeforeCheckIn()).isEqualTo(30 * 60);
    }

    @Test
    void amountsAreSplitExactlyAndNeverExceedThePayment() {
        Decision half = at(Duration.ofHours(30));
        assertThat(half.refund()).isEqualByComparingTo("600000");
        assertThat(half.retained()).isEqualByComparingTo("600000");
        // odd amount: rounding goes in the platform's favour by at most one minor unit, never above the payment
        Decision odd = policy.forCancellation(new BigDecimal("1001.01"), CHECK_IN, checkIn.minus(Duration.ofHours(30)));
        assertThat(odd.refund()).isEqualByComparingTo("500.50");
        assertThat(odd.retained()).isEqualByComparingTo("500.51");
        assertThat(odd.refund().add(odd.retained())).isEqualByComparingTo("1001.01");
        Decision none = at(Duration.ofHours(1));
        assertThat(none.refund()).isEqualByComparingTo("0");
        assertThat(none.refundable()).isFalse();
        assertThat(none.retained()).isEqualByComparingTo(PAID);
    }

    @Test
    void unfulfilledBookingsAreRefundedInFull() {
        Decision late = policy.forUnfulfilled(PAID, RefundPolicy.Reason.PAID_AFTER_EXPIRY);
        assertThat(late.percent()).isEqualTo(100);
        assertThat(late.refund()).isEqualByComparingTo(PAID);
        assertThat(late.retained()).isEqualByComparingTo("0");
        assertThatThrownBy(() -> policy.forUnfulfilled(PAID, RefundPolicy.Reason.CUSTOMER_CANCELLATION))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void policyIsConfigurable() {
        RefundPolicyProperties props = new RefundPolicyProperties();
        props.setCheckInTime(LocalTime.of(12, 0));
        props.setTiers(List.of(new RefundPolicyProperties.Tier(0, 30), new RefundPolicyProperties.Tier(72, 80)));
        props.setDefaultPercent(10);
        props.setUnfulfilledPercent(100);
        RefundPolicy custom = new RefundPolicy(props, new BookingProperties());
        Instant noon = Instant.parse("2027-01-10T05:00:00Z");
        assertThat(custom.checkInInstant(CHECK_IN)).isEqualTo(noon);
        assertThat(custom.forCancellation(PAID, CHECK_IN, noon.minus(Duration.ofHours(80))).percent()).isEqualTo(80);
        assertThat(custom.forCancellation(PAID, CHECK_IN, noon.minus(Duration.ofHours(1))).percent()).isEqualTo(30);
        assertThat(custom.forCancellation(PAID, CHECK_IN, noon.plus(Duration.ofHours(1))).percent()).as("after check-in -> default").isEqualTo(10);
    }
}
