package com.hotelbooking.booking.booking;

import com.hotelbooking.booking.config.BookingProperties;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

/**
 * Expires unpaid holds and completes finished stays. Safe with several instances: each booking is processed in its own
 * transaction behind a row lock and a conditional transition, so a booking is handled once whoever runs the job.
 */
@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(prefix = "booking.jobs", name = "enabled", havingValue = "true", matchIfMissing = true)
public class BookingLifecycleJobs {

    private final BookingRepository bookings;
    private final BookingCommandService commands;
    private final BookingProperties properties;
    private final MeterRegistry meterRegistry;

    @Scheduled(fixedDelayString = "${booking.jobs.expiry-interval:30s}", initialDelayString = "${booking.jobs.initial-delay:10s}")
    public void expireHolds() {
        List<Long> ids = bookings.findExpiredHolds(Instant.now(), properties.getJobs().getBatchSize());
        int expired = 0;
        for (Long id : ids) {
            try {
                if (commands.expire(id)) {
                    expired++;
                }
            } catch (RuntimeException ex) {
                log.error("Failed to expire booking {}", id, ex);
            }
        }
        if (expired > 0) {
            meterRegistry.counter("booking.expired").increment(expired);
            log.info("Expired {} unpaid booking(s)", expired);
        }
    }

    @Scheduled(cron = "${booking.jobs.completion-cron:0 5 * * * *}", zone = "${booking.zone:Asia/Ho_Chi_Minh}")
    public void completeFinishedStays() {
        LocalDate today = LocalDate.now(properties.getZone());
        int completed = 0;
        List<Long> ids;
        do {
            ids = bookings.findFinishedStays(today, properties.getJobs().getBatchSize());
            for (Long id : ids) {
                try {
                    if (commands.complete(id)) {
                        completed++;
                    }
                } catch (RuntimeException ex) {
                    log.error("Failed to complete booking {}", id, ex);
                }
            }
        } while (ids.size() == properties.getJobs().getBatchSize() && completed > 0);
        if (completed > 0) {
            meterRegistry.counter("booking.completed").increment(completed);
            log.info("Completed {} finished stay(s)", completed);
        }
    }
}
