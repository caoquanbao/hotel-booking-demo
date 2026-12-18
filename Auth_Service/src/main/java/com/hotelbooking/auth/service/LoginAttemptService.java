package com.hotelbooking.auth.service;

import com.hotelbooking.auth.config.AuthProperties;
import com.hotelbooking.auth.entity.AuthStatus;
import com.hotelbooking.auth.entity.SecurityEventType;
import com.hotelbooking.auth.entity.User;
import com.hotelbooking.auth.repository.UserRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;

/**
 * Persistent per-account password-failure counter (single counter, replaces the former double counting in
 * AccountLockService + AuthService, AUDIT SEC-09). Runs in its own committed transaction: callers decide what to
 * throw <em>after</em> the counter is safely stored.
 */
@Service
@RequiredArgsConstructor
public class LoginAttemptService {

    private final UserRepository userRepository;
    private final SecurityAuditService auditService;
    private final AuthProperties properties;

    public enum Outcome { COUNTED, LOCKED }

    @Transactional
    public Outcome recordPasswordFailure(long userId, ClientInfo client) {
        User user = userRepository.findByIdForUpdate(userId).orElseThrow();
        int failures = user.getFailedPasswordAttempts() + 1;
        auditService.log(userId, SecurityEventType.LOGIN_FAILED, client, "wrong password, consecutive=" + failures);
        if (failures >= properties.getLockout().getMaxPasswordFailures()) {
            // Lock for a while AND require OTP step-up on the next correct password (both behaviours existed before).
            user.setFailedPasswordAttempts(0);
            user.setLockUntil(Instant.now().plus(properties.getLockout().getLockDuration()));
            user.setAuthStatus(AuthStatus.OTP_REQUIRED);
            user.setFailedOtpAttempts(0);
            user.setOtpCooldownUntil(null);
            auditService.log(userId, SecurityEventType.ACCOUNT_LOCKED, client, "too many wrong passwords");
            auditService.log(userId, SecurityEventType.OTP_REQUIRED, client, "step-up after lock");
            return Outcome.LOCKED;
        }
        user.setFailedPasswordAttempts(failures);
        return Outcome.COUNTED;
    }

    @Transactional
    public void recordSuccess(long userId) {
        userRepository.resetPasswordFailures(userId);
    }
}
