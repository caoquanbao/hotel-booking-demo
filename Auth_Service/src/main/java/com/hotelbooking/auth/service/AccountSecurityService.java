package com.hotelbooking.auth.service;

import com.hotelbooking.auth.client.NotificationClient;
import com.hotelbooking.auth.dto.ChangePasswordRequest;
import com.hotelbooking.auth.dto.ForgotPasswordRequest;
import com.hotelbooking.auth.dto.NotificationMetadata;
import com.hotelbooking.auth.dto.NotificationRecipient;
import com.hotelbooking.auth.dto.NotificationRequest;
import com.hotelbooking.auth.dto.ResetPasswordRequest;
import com.hotelbooking.auth.entity.EmailVerificationToken;
import com.hotelbooking.auth.entity.PasswordResetToken;
import com.hotelbooking.auth.entity.User;
import com.hotelbooking.auth.exception.EmailAlreadyExistsException;
import com.hotelbooking.auth.exception.InvalidCredentialsException;
import com.hotelbooking.auth.exception.InvalidTokenException;
import com.hotelbooking.auth.exception.TokenAlreadyUsedException;
import com.hotelbooking.auth.exception.TokenExpiredException;
import com.hotelbooking.auth.repository.EmailVerificationTokenRepository;
import com.hotelbooking.auth.repository.PasswordResetTokenRepository;
import com.hotelbooking.auth.repository.RefreshTokenRepository;
import com.hotelbooking.auth.repository.UserRepository;
import com.hotelbooking.auth.util.SecureToken;
import com.hotelbooking.auth.util.TokenHash;
import lombok.RequiredArgsConstructor;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Map;

@Service
@RequiredArgsConstructor
public class AccountSecurityService {

    private final UserRepository userRepository;
    private final RefreshTokenRepository refreshTokenRepository;
    private final PasswordResetTokenRepository passwordResetTokenRepository;
    private final EmailVerificationTokenRepository emailVerificationTokenRepository;
    private final PasswordEncoder passwordEncoder;
    private final NotificationClient notificationClient;

    private final String frontendBaseUrl = "http://localhost:3000";
    private final String backendBaseUrl = "http://localhost:8080";

    @Transactional
    public void forgotPassword(ForgotPasswordRequest req) {
        userRepository.findByEmail(req.getEmail()).ifPresent(user -> {
            passwordResetTokenRepository.deleteByUser_Id(user.getId());

            String raw = SecureToken.generate();
            String hash = TokenHash.sha256Hex(raw);

            PasswordResetToken token = PasswordResetToken.builder()
                    .tokenHash(hash)
                    .user(user)
                    .expiresAt(Instant.now().plus(15, ChronoUnit.MINUTES))
                    .build();

            passwordResetTokenRepository.save(token);

            String link = frontendBaseUrl + "/reset-password?token=" + raw;

            notificationClient.send(NotificationRequest.builder()
                    .type("RESET_PASSWORD")
                    .recipient(NotificationRecipient.builder()
                            .email(user.getEmail())
                            .name(user.getEmail())
                            .build())
                    .payload(Map.of(
                            "resetLink", link,
                            "expiredInMinutes", 15
                    ))
                    .metadata(NotificationMetadata.builder()
                            .idempotencyKey("reset-password-user-" + user.getId() + "-token-" + hash)
                            .build())
                    .build());
        });
    }

    @Transactional
    public void resetPassword(ResetPasswordRequest req) {
        String hash = TokenHash.sha256Hex(req.getToken());

        PasswordResetToken token = passwordResetTokenRepository.findByTokenHash(hash)
                .orElseThrow(InvalidTokenException::new);

        if (token.getUsedAt() != null) {
            throw new TokenAlreadyUsedException();
        }
        if (token.getExpiresAt().isBefore(Instant.now())) {
            throw new TokenExpiredException();
        }

        User user = token.getUser();
        user.setPassword(passwordEncoder.encode(req.getNewPassword()));
        userRepository.save(user);

        token.setUsedAt(Instant.now());
        passwordResetTokenRepository.save(token);

        refreshTokenRepository.deleteByUser_Id(user.getId());
    }

    @Transactional
    public void registerAndSendVerifyLink(String email, String rawPassword) {
        if (userRepository.findByEmail(email).isPresent()) {
            throw new EmailAlreadyExistsException();
        }

        User user = User.builder()
                .email(email)
                .password(passwordEncoder.encode(rawPassword))
                .provider(User.AuthProvider.LOCAL)
                .role("USER")
                .emailVerified(false)
                .build();

        userRepository.save(user);
        emailVerificationTokenRepository.deleteByUser_Id(user.getId());

        String raw = SecureToken.generate();
        String hash = TokenHash.sha256Hex(raw);

        EmailVerificationToken token = EmailVerificationToken.builder()
                .tokenHash(hash)
                .user(user)
                .expiresAt(Instant.now().plus(24, ChronoUnit.HOURS))
                .build();

        emailVerificationTokenRepository.save(token);

        String link = backendBaseUrl + "/api/auth/verify-email?token=" + raw;

        notificationClient.send(NotificationRequest.builder()
                .type("VERIFY_EMAIL")
                .recipient(NotificationRecipient.builder()
                        .email(user.getEmail())
                        .name(user.getEmail())
                        .build())
                .payload(Map.of(
                        "verificationLink", link,
                        "expiredInMinutes", 24 * 60
                ))
                .metadata(NotificationMetadata.builder()
                        .idempotencyKey("verify-email-user-" + user.getId() + "-token-" + hash)
                        .build())
                .build());
    }

    @Transactional
    public void verifyEmail(String rawToken) {
        String hash = TokenHash.sha256Hex(rawToken);

        EmailVerificationToken token = emailVerificationTokenRepository.findByTokenHash(hash)
                .orElseThrow(InvalidTokenException::new);

        if (token.getUsedAt() != null) {
            throw new TokenAlreadyUsedException();
        }
        if (token.getExpiresAt().isBefore(Instant.now())) {
            throw new TokenExpiredException();
        }

        User user = token.getUser();
        user.setEmailVerified(true);
        userRepository.save(user);

        token.setUsedAt(Instant.now());
        emailVerificationTokenRepository.save(token);
    }

    @Transactional
    public void changePassword(User user, ChangePasswordRequest req) {
        if (!passwordEncoder.matches(req.getOldPassword(), user.getPassword())) {
            throw new InvalidCredentialsException();
        }

        user.setPassword(passwordEncoder.encode(req.getNewPassword()));
        userRepository.save(user);

        refreshTokenRepository.deleteByUser_Id(user.getId());
    }
}
