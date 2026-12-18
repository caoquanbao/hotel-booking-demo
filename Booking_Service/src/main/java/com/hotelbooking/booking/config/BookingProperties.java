package com.hotelbooking.booking.config;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

import java.time.Duration;
import java.time.ZoneId;

@Getter
@Setter
@Validated
@ConfigurationProperties(prefix = "booking")
public class BookingProperties {

    /** Hotel-local time zone used for "today", check-in and completion decisions. */
    private ZoneId zone = ZoneId.of("Asia/Ho_Chi_Minh");
    /** How long a PENDING_PAYMENT booking holds its rooms. */
    private Duration holdTtl = Duration.ofMinutes(15);
    @Min(1)
    @Max(365)
    private int maxNights = 30;
    @Min(1)
    @Max(100)
    private int maxRoomsPerBooking = 10;
    /** Bookings are confirmable up to this many days ahead (inventory horizon). */
    private int maxAdvanceDays = 365;
    private Jobs jobs = new Jobs();

    @Getter
    @Setter
    public static class Jobs {
        private Duration expiryInterval = Duration.ofSeconds(30);
        private int batchSize = 100;
    }
}
