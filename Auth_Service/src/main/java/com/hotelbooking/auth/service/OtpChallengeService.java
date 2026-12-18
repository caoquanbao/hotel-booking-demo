package com.hotelbooking.auth.service;

import com.hotelbooking.common.notification.NotificationRequests;
import com.hotelbooking.auth.config.AuthProperties;
import com.hotelbooking.auth.entity.AuthStatus;
import com.hotelbooking.auth.entity.LoginOtp;
import com.hotelbooking.auth.entity.SecurityEventType;
import com.hotelbooking.auth.entity.User;
import com.hotelbooking.auth.repository.LoginOtpRepository;
import com.hotelbooking.auth.repository.UserRepository;
import com.hotelbooking.auth.util.OtpCodes;
import com.hotelbooking.auth.util.SecureToken;
import com.hotelbooking.auth.util.TokenHash;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.Map;
import java.util.Optional;

/**
 * Login OTP challenges (AUDIT SEC-06, SEC-10).
 * <ul>
 *   <li>A challenge is created only after the password was verified; its random id is returned only to that caller
 *       and is required to verify or resend, so the OTP cannot be attacked with the e-mail alone.</li>
 *   <li>The code is delivered through the outbox ({@code LOGIN_OTP} e-mail) and stored only as an HMAC.</li>
 *   <li>Wrong codes are counted on the challenge and the user in a committed transaction; after
 *       {@code maxAttempts} the challenge is invalidated and the account enters an OTP cooldown.</li>
 * </ul>
 * Methods return outcomes instead of throwing so that counters are committed before the caller reports an error.
 */
@Service
@RequiredArgsConstructor
public class OtpChallengeService {

    private final LoginOtpRepository otpRepository;
    private final UserRepository userRepository;
    private final NotificationRequests notifications;
    private final SecurityAuditService auditService;
    private final AuthProperties properties;

    public record Challenge(String challengeId, long expiresInSeconds) {
    }

    public enum VerifyStatus { SUCCESS, WRONG_CODE, COOLDOWN, INVALID }

    public record VerifyOutcome(VerifyStatus status, User user) {
    }

    public enum ResendStatus { SENT, TOO_SOON, INVALID }

    @Transactional
    public Challenge issue(User user, ClientInfo client) {
        Instant now = Instant.now();
        otpRepository.invalidateActive(user.getId(), now);
        String challengeId = SecureToken.generate();
        String code = OtpCodes.generate();
        LoginOtp otp = new LoginOtp();
        otp.setUser(user);
        otp.setChallengeHash(TokenHash.sha256Hex(challengeId));
        otp.setOtpHash(OtpCodes.hash(code, user.getId(), properties.getOtp().getSecret()));
        otp.setExpiresAt(now.plus(properties.getOtp().getTtl()));
        otp.setLastSentAt(now);
        otp.setCreatedAt(now);
        otpRepository.save(otp);
        send(user, code, otp);
        auditService.log(user.getId(), SecurityEventType.OTP_SENT, client, null);
        return new Challenge(challengeId, properties.getOtp().getTtl().toSeconds());
    }

    @Transactional
    public ResendStatus resend(String challengeId, String email, ClientInfo client) {
        Instant now = Instant.now();
        Optional<LoginOtp> found = otpRepository.findByChallengeHashForUpdate(TokenHash.sha256Hex(challengeId));
        if (found.isEmpty() || !found.get().isActive(now) || !found.get().getUser().getEmail().equals(email)) {
            return ResendStatus.INVALID;
        }
        LoginOtp otp = found.get();
        if (otp.getLastSentAt().plus(properties.getOtp().getResendInterval()).isAfter(now)
                || otp.getSendCount() >= properties.getOtp().getMaxSendsPerChallenge()) {
            return ResendStatus.TOO_SOON;
        }
        String code = OtpCodes.generate();
        otp.setOtpHash(OtpCodes.hash(code, otp.getUser().getId(), properties.getOtp().getSecret()));
        otp.setLastSentAt(now);
        otp.setSendCount(otp.getSendCount() + 1);
        otp.setExpiresAt(now.plus(properties.getOtp().getTtl()));
        send(otp.getUser(), code, otp);
        auditService.log(otp.getUser().getId(), SecurityEventType.OTP_SENT, client, "resend");
        return ResendStatus.SENT;
    }

    @Transactional
    public VerifyOutcome verify(String challengeId, String email, String code, ClientInfo client) {
        Instant now = Instant.now();
        Optional<LoginOtp> found = otpRepository.findByChallengeHashForUpdate(TokenHash.sha256Hex(challengeId));
        if (found.isEmpty() || !found.get().getUser().getEmail().equals(email)) {
            return new VerifyOutcome(VerifyStatus.INVALID, null);
        }
        LoginOtp otp = found.get();
        User user = userRepository.findByIdForUpdate(otp.getUser().getId()).orElseThrow();
        if (user.isInOtpCooldown(now)) {
            return new VerifyOutcome(VerifyStatus.COOLDOWN, user);
        }
        if (!otp.isActive(now) || user.getAuthStatus() != AuthStatus.OTP_REQUIRED) {
            return new VerifyOutcome(VerifyStatus.INVALID, user);
        }
        String expected = OtpCodes.hash(code, user.getId(), properties.getOtp().getSecret());
        if (!OtpCodes.constantTimeEquals(expected, otp.getOtpHash())) {
            otp.setFailedAttempts(otp.getFailedAttempts() + 1);
            user.setFailedOtpAttempts(user.getFailedOtpAttempts() + 1);
            auditService.log(user.getId(), SecurityEventType.OTP_FAILED, client, "attempt=" + otp.getFailedAttempts());
            if (otp.getFailedAttempts() >= properties.getOtp().getMaxAttempts()) {
                otp.setInvalidatedAt(now);
                user.setOtpCooldownUntil(now.plus(properties.getOtp().getCooldown()));
                user.setFailedOtpAttempts(0);
                auditService.log(user.getId(), SecurityEventType.OTP_COOLDOWN, client, null);
                return new VerifyOutcome(VerifyStatus.COOLDOWN, user);
            }
            return new VerifyOutcome(VerifyStatus.WRONG_CODE, user);
        }
        otp.setUsedAt(now);
        user.setAuthStatus(AuthStatus.NORMAL);
        user.setFailedOtpAttempts(0);
        user.setFailedPasswordAttempts(0);
        user.setOtpCooldownUntil(null);
        user.setLockUntil(null);
        auditService.log(user.getId(), SecurityEventType.OTP_SUCCESS, client, null);
        return new VerifyOutcome(VerifyStatus.SUCCESS, user);
    }

    private void send(User user, String code, LoginOtp otp) {
        notifications.email("LOGIN_OTP", "User", String.valueOf(user.getId()), user.getEmail(),
                Map.of("otp", code, "expiredInMinutes", properties.getOtp().getTtl().toMinutes()),
                "login-otp-" + otp.getChallengeHash().substring(0, 16) + "-" + otp.getSendCount());
    }
}
