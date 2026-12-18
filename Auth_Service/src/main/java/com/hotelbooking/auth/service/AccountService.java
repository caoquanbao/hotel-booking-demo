package com.hotelbooking.auth.service;

import com.hotelbooking.common.notification.NotificationRequests;
import com.hotelbooking.auth.config.AuthProperties;
import com.hotelbooking.auth.entity.AuthProvider;
import com.hotelbooking.auth.entity.EmailVerificationToken;
import com.hotelbooking.auth.entity.PasswordResetToken;
import com.hotelbooking.auth.entity.RefreshToken;
import com.hotelbooking.auth.entity.Role;
import com.hotelbooking.auth.entity.SecurityEventType;
import com.hotelbooking.auth.entity.User;
import com.hotelbooking.auth.repository.EmailVerificationTokenRepository;
import com.hotelbooking.auth.repository.PasswordResetTokenRepository;
import com.hotelbooking.auth.repository.UserRepository;
import com.hotelbooking.auth.security.PasswordPolicy;
import com.hotelbooking.auth.util.SecureToken;
import com.hotelbooking.auth.util.TokenHash;
import com.hotelbooking.common.outbox.OutboxWriter;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.Instant;
import java.util.Map;

/**
 * Registration, e-mail verification and password flows. E-mails go out through the outbox after commit, so a
 * Notification outage no longer fails (or rolls back) these operations (AUDIT ARC-03).
 */
@Service
@RequiredArgsConstructor
public class AccountService {

    private static final Duration VERIFY_TTL = Duration.ofHours(24);
    private static final Duration RESET_TTL = Duration.ofMinutes(15);

    private final UserRepository userRepository;
    private final EmailVerificationTokenRepository verificationTokens;
    private final PasswordResetTokenRepository resetTokens;
    private final RefreshTokenService refreshTokenService;
    private final PasswordEncoder passwordEncoder;
    private final NotificationRequests notifications;
    private final OutboxWriter outboxWriter;
    private final SecurityAuditService auditService;
    private final AuthProperties properties;

    @Transactional
    public User register(String rawEmail, String rawPassword, ClientInfo client) {
        String email = AuthService.normalize(rawEmail);
        PasswordPolicy.validate(rawPassword);
        if (userRepository.existsByEmail(email)) {
            throw AuthErrors.emailAlreadyExists();
        }
        User user;
        try {
            user = userRepository.saveAndFlush(User.builder()
                    .email(email)
                    .passwordHash(passwordEncoder.encode(rawPassword))
                    .provider(AuthProvider.LOCAL)
                    .role(Role.USER)
                    .emailVerified(false)
                    .build());
        } catch (DataIntegrityViolationException ex) {
            throw AuthErrors.emailAlreadyExists();
        }
        publishUserRegistered(user);
        sendVerificationEmail(user);
        auditService.log(user.getId(), SecurityEventType.REGISTERED, client, null);
        return user;
    }

    /** Publishes {@code auth.user.registered} (consumed by Booking to build reviewer profiles). */
    public void publishUserRegistered(User user) {
        outboxWriter.append("User", String.valueOf(user.getId()), "auth.user.registered", 1, Map.of(
                "userId", user.getId(),
                "email", user.getEmail(),
                "role", user.getRole().name(),
                "registeredAt", Instant.now().toString()));
    }

    private void sendVerificationEmail(User user) {
        String raw = SecureToken.generate();
        String hash = TokenHash.sha256Hex(raw);
        verificationTokens.save(EmailVerificationToken.builder()
                .tokenHash(hash).user(user).createdAt(Instant.now()).expiresAt(Instant.now().plus(VERIFY_TTL)).build());
        String link = properties.getLinks().getPublicApiBaseUrl() + "/api/auth/verify-email?token=" + raw;
        notifications.email("VERIFY_EMAIL", "User", String.valueOf(user.getId()), user.getEmail(),
                Map.of("verificationLink", link, "expiredInMinutes", VERIFY_TTL.toMinutes()),
                "verify-email-" + hash.substring(0, 32));
    }

    @Transactional
    public void verifyEmail(String rawToken, ClientInfo client) {
        EmailVerificationToken token = verificationTokens.findByTokenHash(TokenHash.sha256Hex(rawToken))
                .orElseThrow(AuthErrors::invalidToken);
        if (verificationTokens.consume(token.getId(), Instant.now()) != 1) {
            throw AuthErrors.invalidToken();
        }
        User user = userRepository.findByIdForUpdate(token.getUser().getId()).orElseThrow();
        user.setEmailVerified(true);
        auditService.log(user.getId(), SecurityEventType.EMAIL_VERIFIED, client, null);
    }

    /** Always succeeds from the caller's point of view (no account enumeration). */
    @Transactional
    public void forgotPassword(String rawEmail, ClientInfo client) {
        userRepository.findByEmail(AuthService.normalize(rawEmail))
                .filter(u -> u.getProvider() == AuthProvider.LOCAL)
                .ifPresent(user -> {
                    Instant now = Instant.now();
                    resetTokens.invalidateForUser(user.getId(), now);
                    String raw = SecureToken.generate();
                    String hash = TokenHash.sha256Hex(raw);
                    resetTokens.save(PasswordResetToken.builder()
                            .tokenHash(hash).user(user).createdAt(now).expiresAt(now.plus(RESET_TTL)).build());
                    String link = properties.getLinks().getFrontendBaseUrl() + "/reset-password?token=" + raw;
                    notifications.email("RESET_PASSWORD", "User", String.valueOf(user.getId()), user.getEmail(),
                            Map.of("resetLink", link, "expiredInMinutes", RESET_TTL.toMinutes()),
                            "reset-password-" + hash.substring(0, 32));
                    auditService.log(user.getId(), SecurityEventType.PASSWORD_RESET_REQUESTED, client, null);
                });
    }

    @Transactional
    public void resetPassword(String rawToken, String newPassword, ClientInfo client) {
        PasswordPolicy.validate(newPassword);
        PasswordResetToken token = resetTokens.findByTokenHash(TokenHash.sha256Hex(rawToken))
                .orElseThrow(AuthErrors::invalidToken);
        if (resetTokens.consume(token.getId(), Instant.now()) != 1) {
            throw AuthErrors.invalidToken();
        }
        User user = userRepository.findByIdForUpdate(token.getUser().getId()).orElseThrow();
        applyNewPassword(user, newPassword);
        auditService.log(user.getId(), SecurityEventType.PASSWORD_RESET, client, null);
    }

    @Transactional
    public void changePassword(long userId, String oldPassword, String newPassword, ClientInfo client) {
        User user = userRepository.findByIdForUpdate(userId).orElseThrow(AuthErrors::invalidCredentials);
        if (user.getPasswordHash() == null || !passwordEncoder.matches(oldPassword, user.getPasswordHash())) {
            throw AuthErrors.invalidCredentials();
        }
        PasswordPolicy.validate(newPassword);
        applyNewPassword(user, newPassword);
        auditService.log(user.getId(), SecurityEventType.PASSWORD_CHANGED, client, null);
    }

    private void applyNewPassword(User user, String newPassword) {
        user.setPasswordHash(passwordEncoder.encode(newPassword));
        user.setPasswordChangedAt(Instant.now());
        user.setTokenVersion(user.getTokenVersion() + 1);
        user.setFailedPasswordAttempts(0);
        user.setLockUntil(null);
        refreshTokenService.revokeAll(user.getId(), RefreshToken.REASON_PASSWORD);
    }
}
