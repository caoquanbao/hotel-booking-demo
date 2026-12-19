package com.hotelbooking.booking.refund;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

import java.time.LocalTime;
import java.util.ArrayList;
import java.util.List;

/**
 * Refund policy configuration ({@code booking.refund-policy.*}). The defaults are the DEMO policy agreed with the owner
 * (2026-12-19), not a rule for every hotel: >= 48h before check-in 100 %, 24 to < 48h 50 %, < 24h or after check-in 0 %,
 * money received for a booking that can no longer be honoured 100 %. This class and {@link RefundPolicy} are the only
 * place the policy lives; no other service computes refunds.
 */
@Getter
@Setter
@Validated
@ConfigurationProperties(prefix = "booking.refund-policy")
public class RefundPolicyProperties {

    /** Hotel-local check-in time; hours before check-in are measured to {@code checkIn date + this time} in booking.zone. */
    @NotNull
    private LocalTime checkInTime = LocalTime.of(14, 0);

    /** Tiers, any order; the tier with the largest {@code minHoursBefore} that is still satisfied applies. */
    @Valid
    private List<Tier> tiers = new ArrayList<>(List.of(new Tier(48, 100), new Tier(24, 50)));

    /** Percent refunded when no tier matches (less than the smallest tier, or after check-in). */
    @Min(0)
    @Max(100)
    private int defaultPercent = 0;

    /** Percent refunded when the customer paid but the booking cannot be provided (expired hold, cancelled order). */
    @Min(0)
    @Max(100)
    private int unfulfilledPercent = 100;

    @Getter
    @Setter
    public static class Tier {
        @Min(0)
        private int minHoursBefore;
        @Min(0)
        @Max(100)
        private int percent;

        public Tier() {
        }

        public Tier(int minHoursBefore, int percent) {
            this.minHoursBefore = minHoursBefore;
            this.percent = percent;
        }
    }
}
