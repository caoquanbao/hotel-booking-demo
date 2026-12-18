package com.hotelbooking.auth.config;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

@Getter
@Setter
@Validated
@ConfigurationProperties(prefix = "auth")
public class AuthProperties {

    @Valid
    private Jwt jwt = new Jwt();
    private Duration refreshTokenTtl = Duration.ofDays(7);
    @Valid
    private Otp otp = new Otp();
    private Lockout lockout = new Lockout();
    private Links links = new Links();
    private RateLimit rateLimit = new RateLimit();
    @Valid
    private List<ServiceClient> serviceClients = new ArrayList<>();
    private Google google = new Google();
    private DevSeed devSeed = new DevSeed();

    @Getter
    @Setter
    public static class Jwt {
        @NotBlank
        private String issuer = "hotel-booking-auth";
        /** Audience of end-user access tokens. */
        @NotBlank
        private String audience = "hotel-booking-api";
        /** Audience of service (client-credentials) tokens. */
        @NotBlank
        private String internalAudience = "hotel-booking-internal";
        private Duration accessTokenTtl = Duration.ofMinutes(15);
        private Duration serviceTokenTtl = Duration.ofMinutes(5);
        /** PKCS#8 PEM of the RSA signing key (production). */
        private String privateKeyPem;
        /** X.509 SubjectPublicKeyInfo PEM matching the private key. */
        private String publicKeyPem;
        /** Generate an ephemeral key at startup when no PEM is configured. Must be false in prod. */
        private boolean generateKeyIfMissing = false;
    }

    @Getter
    @Setter
    public static class Otp {
        /** HMAC key for OTP hashes (min 32 chars). */
        @NotBlank
        @Size(min = 32, message = "auth.otp.secret must be at least 32 characters")
        private String secret;
        private Duration ttl = Duration.ofMinutes(5);
        private int maxAttempts = 5;
        private Duration cooldown = Duration.ofMinutes(10);
        private Duration resendInterval = Duration.ofSeconds(60);
        private int maxSendsPerChallenge = 5;
    }

    @Getter
    @Setter
    public static class Lockout {
        private int maxPasswordFailures = 5;
        private Duration lockDuration = Duration.ofMinutes(15);
    }

    @Getter
    @Setter
    public static class Links {
        /** Base URL of the web frontend (reset-password page, OAuth2 callback). */
        private String frontendBaseUrl = "http://localhost:3000";
        /** Public base URL of the API as seen by users (e-mail verification link). */
        private String publicApiBaseUrl = "http://localhost:8000";
    }

    @Getter
    @Setter
    public static class RateLimit {
        private Duration window = Duration.ofMinutes(5);
        private int loginPerIp = 30;
        private int loginPerEmail = 10;
        private int otpVerifyPerChallenge = 10;
        private int otpChallengesPerUserPerHour = 10;
        private int passwordResetPerEmailPerHour = 5;
        private int registerPerIpPerHour = 20;
    }

    @Getter
    @Setter
    public static class ServiceClient {
        @NotBlank
        private String clientId;
        @NotBlank
        @Size(min = 24, message = "service client secrets must be at least 24 characters")
        private String clientSecret;
        private List<String> scopes = new ArrayList<>();
    }

    @Getter
    @Setter
    public static class Google {
        private boolean enabled = false;
    }

    @Getter
    @Setter
    public static class DevSeed {
        private boolean enabled = false;
        private String password = "Demo@12345";
    }
}
