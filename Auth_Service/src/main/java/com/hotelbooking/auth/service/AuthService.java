package com.hotelbooking.auth.service;

import com.hotelbooking.auth.config.AuthProperties;
import com.hotelbooking.auth.dto.AuthResponse;
import com.hotelbooking.auth.entity.AuthProvider;
import com.hotelbooking.auth.entity.AuthStatus;
import com.hotelbooking.auth.entity.RefreshToken;
import com.hotelbooking.auth.entity.SecurityEventType;
import com.hotelbooking.auth.entity.User;
import com.hotelbooking.auth.repository.UserRepository;
import com.hotelbooking.auth.security.TokenService;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.Locale;
import java.util.Optional;

/**
 * Login orchestration. Deliberately <b>not</b> one big transaction: each step commits on its own (failure counters,
 * OTP issuance, token issuance) and errors are raised only afterwards, so a rejected login can never roll back the
 * protection state it just recorded (root cause of AUDIT SEC-06 / SEC-09).
 * <p>
 * Order: rate limit → password check → lock check → e-mail verified → OTP step-up → tokens.
 * The OTP is never generated before the password has been verified (AUDIT SEC-10).
 */
@Slf4j
@Service
public class AuthService {

    /** BCrypt hash of a random string; compared against when the user does not exist to keep timing uniform. */
    private static final String DUMMY_HASH = "$2a$10$7EqJtq98hPqEX7fNZaFWoOhi5BWX4Z6K3n0bWlzG6WQcxH0cT4m9K";

    private final UserRepository userRepository;
    private final PasswordEncoder passwordEncoder;
    private final TokenService tokenService;
    private final RefreshTokenService refreshTokenService;
    private final LoginAttemptService loginAttemptService;
    private final OtpChallengeService otpChallengeService;
    private final SecurityAuditService auditService;
    private final RateLimiter rateLimiter;
    private final AuthProperties properties;
    private final MeterRegistry meterRegistry;

    public AuthService(UserRepository userRepository, PasswordEncoder passwordEncoder, TokenService tokenService,
                       RefreshTokenService refreshTokenService, LoginAttemptService loginAttemptService,
                       OtpChallengeService otpChallengeService, SecurityAuditService auditService,
                       RateLimiter rateLimiter, AuthProperties properties, MeterRegistry meterRegistry) {
        this.userRepository = userRepository;
        this.passwordEncoder = passwordEncoder;
        this.tokenService = tokenService;
        this.refreshTokenService = refreshTokenService;
        this.loginAttemptService = loginAttemptService;
        this.otpChallengeService = otpChallengeService;
        this.auditService = auditService;
        this.rateLimiter = rateLimiter;
        this.properties = properties;
        this.meterRegistry = meterRegistry;
    }

    public AuthResponse login(String rawEmail, String password, ClientInfo client) {
        String email = normalize(rawEmail);
        AuthProperties.RateLimit limits = properties.getRateLimit();
        if (!rateLimiter.tryAcquire("login:ip:" + client.ip(), limits.getLoginPerIp(), limits.getWindow())
                || !rateLimiter.tryAcquire("login:email:" + email, limits.getLoginPerEmail(), limits.getWindow())) {
            count("rate_limited");
            throw AuthErrors.tooManyRequests();
        }

        Optional<User> found = userRepository.findByEmail(email);
        if (found.isEmpty() || found.get().getPasswordHash() == null) {
            passwordEncoder.matches(password, DUMMY_HASH);
            count("invalid_credentials");
            throw AuthErrors.invalidCredentials();
        }
        User user = found.get();
        Instant now = Instant.now();

        if (user.isLocked(now)) {
            count("locked");
            throw AuthErrors.accountLocked();
        }
        if (!passwordEncoder.matches(password, user.getPasswordHash())) {
            LoginAttemptService.Outcome outcome = loginAttemptService.recordPasswordFailure(user.getId(), client);
            count("invalid_credentials");
            throw outcome == LoginAttemptService.Outcome.LOCKED ? AuthErrors.accountLocked() : AuthErrors.invalidCredentials();
        }
        if (user.getProvider() == AuthProvider.LOCAL && !user.isEmailVerified()) {
            auditService.log(user.getId(), SecurityEventType.LOGIN_FAILED, client, "email not verified");
            count("email_not_verified");
            throw AuthErrors.emailNotVerified();
        }
        if (user.getAuthStatus() == AuthStatus.OTP_REQUIRED) {
            if (user.isInOtpCooldown(now)) {
                throw AuthErrors.otpCooldown();
            }
            if (!rateLimiter.tryAcquire("otp:challenge:user:" + user.getId(), limits.getOtpChallengesPerUserPerHour(),
                    java.time.Duration.ofHours(1))) {
                throw AuthErrors.tooManyRequests();
            }
            OtpChallengeService.Challenge challenge = otpChallengeService.issue(user, client);
            count("otp_required");
            throw AuthErrors.otpRequired(challenge.challengeId(), challenge.expiresInSeconds());
        }

        loginAttemptService.recordSuccess(user.getId());
        auditService.log(user.getId(), SecurityEventType.LOGIN_SUCCESS, client, null);
        count("success");
        return issueTokens(user, client);
    }

    public AuthResponse verifyOtp(String rawEmail, String challengeId, String otp, ClientInfo client) {
        String email = normalize(rawEmail);
        if (!rateLimiter.tryAcquire("otp:verify:" + challengeId, properties.getRateLimit().getOtpVerifyPerChallenge(),
                properties.getOtp().getTtl())) {
            throw AuthErrors.tooManyRequests();
        }
        OtpChallengeService.VerifyOutcome outcome = otpChallengeService.verify(challengeId, email, otp, client);
        return switch (outcome.status()) {
            case SUCCESS -> issueTokens(outcome.user(), client);
            case COOLDOWN -> throw AuthErrors.otpCooldown();
            case WRONG_CODE, INVALID -> throw AuthErrors.invalidOtp();
        };
    }

    public void resendOtp(String rawEmail, String challengeId, ClientInfo client) {
        OtpChallengeService.ResendStatus status = otpChallengeService.resend(challengeId, normalize(rawEmail), client);
        switch (status) {
            case SENT -> { }
            case TOO_SOON -> throw AuthErrors.otpResendTooSoon();
            case INVALID -> throw AuthErrors.invalidOtp();
        }
    }

    public AuthResponse refresh(String rawRefreshToken, ClientInfo client) {
        RefreshTokenService.Rotation rotation = refreshTokenService.rotate(rawRefreshToken, client);
        return switch (rotation.status()) {
            case ROTATED -> {
                TokenService.IssuedToken access = tokenService.issueAccessToken(rotation.user());
                yield new AuthResponse(access.value(), rotation.newRawToken(), "Bearer", access.expiresInSeconds());
            }
            case ACCOUNT_LOCKED -> throw AuthErrors.accountLocked();
            case INVALID, EXPIRED, REUSE_DETECTED -> throw AuthErrors.invalidRefreshToken();
        };
    }

    /**
     * Logout of the authenticated user only (the old endpoint accepted any e-mail, AUDIT SEC-03).
     * Revokes the family of the presented refresh token; with {@code allSessions} revokes every refresh token and
     * bumps the token version so outstanding access tokens are rejected by the Auth service.
     */
    @Transactional
    public void logout(long userId, String refreshToken, boolean allSessions, ClientInfo client) {
        if (allSessions) {
            refreshTokenService.revokeAll(userId, RefreshToken.REASON_LOGOUT_ALL);
            userRepository.bumpTokenVersion(userId);
            auditService.log(userId, SecurityEventType.LOGOUT_ALL, client, null);
        } else {
            if (refreshToken != null && !refreshToken.isBlank()) {
                refreshTokenService.revokeOwnFamily(refreshToken, userId);
            }
            auditService.log(userId, SecurityEventType.LOGOUT, client, null);
        }
    }

    public AuthResponse issueTokens(User user, ClientInfo client) {
        TokenService.IssuedToken access = tokenService.issueAccessToken(user);
        String refresh = refreshTokenService.issue(user, null, client);
        return new AuthResponse(access.value(), refresh, "Bearer", access.expiresInSeconds());
    }

    public static String normalize(String email) {
        return email == null ? "" : email.trim().toLowerCase(Locale.ROOT);
    }

    private void count(String outcome) {
        meterRegistry.counter("auth.login", "outcome", outcome).increment();
    }
}
