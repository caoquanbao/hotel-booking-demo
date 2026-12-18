package com.hotelbooking.renter.payout;

import com.hotelbooking.common.scheduling.DbLock;
import com.hotelbooking.renter.config.RenterProperties;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.LocalDate;

/** Monthly payout batch, 02:00 on day 10 (original schedule), one instance at a time. */
@Component
@ConditionalOnProperty(name = "renter.jobs.enabled", havingValue = "true", matchIfMissing = true)
public class PayoutJob {

    private static final String LOCK = "renter.payout";

    private final PayoutService payouts;
    private final DbLock lock;
    private final RenterProperties properties;

    public PayoutJob(PayoutService payouts, DbLock lock, RenterProperties properties) {
        this.payouts = payouts;
        this.lock = lock;
        this.properties = properties;
    }

    @Scheduled(cron = "${renter.payout.cron:0 0 2 10 * *}", zone = "${renter.zone:Asia/Ho_Chi_Minh}")
    public void monthly() {
        if (!properties.getPayout().isJobEnabled() || !lock.tryLock(LOCK, Duration.ofMinutes(30))) {
            return;
        }
        try {
            payouts.run(LocalDate.now(properties.getZone()));
        } finally {
            lock.unlock(LOCK);
        }
    }
}
