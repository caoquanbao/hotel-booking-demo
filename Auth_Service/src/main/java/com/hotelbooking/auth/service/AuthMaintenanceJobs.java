package com.hotelbooking.auth.service;

import com.hotelbooking.auth.repository.LoginOtpRepository;
import com.hotelbooking.auth.repository.RefreshTokenRepository;
import com.hotelbooking.common.scheduling.DbLock;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.Instant;

/** Housekeeping: delete expired refresh tokens and OTP challenges (one instance at a time). */
@Slf4j
@Component
@RequiredArgsConstructor
public class AuthMaintenanceJobs {

    private final RefreshTokenRepository refreshTokens;
    private final LoginOtpRepository otps;
    private final DbLock dbLock;

    @Scheduled(cron = "${auth.maintenance.cron:0 23 * * * *}")
    @Transactional
    public void purgeExpired() {
        if (!dbLock.tryLock("auth-purge-expired", Duration.ofMinutes(10))) {
            return;
        }
        Instant cutoff = Instant.now().minus(Duration.ofDays(1));
        int tokens = refreshTokens.deleteExpired(cutoff);
        int codes = otps.deleteExpired(cutoff);
        log.info("Purged {} expired refresh tokens and {} expired OTP challenges", tokens, codes);
    }
}
