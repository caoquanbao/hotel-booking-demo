package com.hotelbooking.auth.service;

import com.hotelbooking.common.web.ApiException;
import org.springframework.http.HttpStatus;

import java.util.Map;

/** Stable error codes of the Auth API. Messages never reveal whether an e-mail exists unless the flow already did. */
public final class AuthErrors {

    private AuthErrors() {
    }

    public static ApiException invalidCredentials() {
        return new ApiException(HttpStatus.UNAUTHORIZED, "INVALID_CREDENTIALS", "Email or password is incorrect");
    }

    public static ApiException accountLocked() {
        return new ApiException(HttpStatus.LOCKED, "ACCOUNT_LOCKED", "Account is temporarily locked, try again later");
    }

    public static ApiException emailNotVerified() {
        return new ApiException(HttpStatus.FORBIDDEN, "EMAIL_NOT_VERIFIED", "Email address is not verified");
    }

    public static ApiException otpRequired(String challengeId, long expiresInSeconds) {
        return new ApiException(HttpStatus.FORBIDDEN, "OTP_REQUIRED", "A one-time code was sent to your email",
                Map.of("challengeId", challengeId, "otpExpiresIn", expiresInSeconds));
    }

    public static ApiException invalidOtp() {
        return new ApiException(HttpStatus.UNAUTHORIZED, "INVALID_OTP", "The one-time code is invalid or expired");
    }

    public static ApiException otpCooldown() {
        return new ApiException(HttpStatus.TOO_MANY_REQUESTS, "OTP_COOLDOWN", "Too many wrong codes, try again later");
    }

    public static ApiException otpResendTooSoon() {
        return new ApiException(HttpStatus.TOO_MANY_REQUESTS, "OTP_RESEND_TOO_SOON", "Please wait before requesting a new code");
    }

    public static ApiException tooManyRequests() {
        return new ApiException(HttpStatus.TOO_MANY_REQUESTS, "TOO_MANY_REQUESTS", "Too many attempts, try again later");
    }

    public static ApiException invalidRefreshToken() {
        return new ApiException(HttpStatus.UNAUTHORIZED, "INVALID_REFRESH_TOKEN", "Refresh token is invalid or expired");
    }

    public static ApiException invalidToken() {
        return new ApiException(HttpStatus.BAD_REQUEST, "INVALID_TOKEN", "Token is invalid, expired or already used");
    }

    public static ApiException emailAlreadyExists() {
        return new ApiException(HttpStatus.CONFLICT, "EMAIL_ALREADY_EXISTS", "An account with this email already exists");
    }

    public static ApiException weakPassword() {
        return new ApiException(HttpStatus.BAD_REQUEST, "WEAK_PASSWORD",
                "Password must be 8-128 characters and contain upper case, lower case, a digit and a special character");
    }

    public static ApiException invalidClient() {
        return new ApiException(HttpStatus.UNAUTHORIZED, "INVALID_CLIENT", "Client authentication failed");
    }
}
