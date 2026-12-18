package com.hotelbooking.auth.dto;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/** Request bodies of the Auth API (validated with Bean Validation). */
public final class AuthDtos {

    private AuthDtos() {
    }

    public record RegisterRequest(@NotBlank @Email @Size(max = 255) String email,
                                  @NotBlank @Size(max = 128) String password) {
    }

    public record LoginRequest(@NotBlank @Email @Size(max = 255) String email,
                               @NotBlank @Size(max = 128) String password) {
    }

    public record OtpVerifyRequest(@NotBlank @Email String email,
                                   @NotBlank @Size(max = 128) String challengeId,
                                   @NotBlank @Pattern(regexp = "\\d{6}") String otp) {
    }

    public record OtpResendRequest(@NotBlank @Email String email,
                                   @NotBlank @Size(max = 128) String challengeId) {
    }

    public record RefreshRequest(@NotBlank @Size(max = 256) String refreshToken) {
    }

    public record LogoutRequest(@Size(max = 256) String refreshToken, Boolean allSessions) {
        public boolean logoutEverywhere() {
            return Boolean.TRUE.equals(allSessions);
        }
    }

    public record ForgotPasswordRequest(@NotBlank @Email @Size(max = 255) String email) {
    }

    public record ResetPasswordRequest(@NotBlank @Size(max = 256) String token,
                                       @NotBlank @Size(max = 128) String newPassword) {
    }

    public record ChangePasswordRequest(@NotBlank @Size(max = 128) String oldPassword,
                                        @NotBlank @Size(max = 128) String newPassword) {
    }

    public record MessageResponse(String message) {
    }

    public record UserProfile(Long id, String email, String role, String provider, boolean emailVerified) {
    }
}
