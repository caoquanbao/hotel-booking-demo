package com.hotelbooking.auth.web;

import com.hotelbooking.auth.dto.AuthDtos.ForgotPasswordRequest;
import com.hotelbooking.auth.dto.AuthDtos.LoginRequest;
import com.hotelbooking.auth.dto.AuthDtos.LogoutRequest;
import com.hotelbooking.auth.dto.AuthDtos.MessageResponse;
import com.hotelbooking.auth.dto.AuthDtos.OtpResendRequest;
import com.hotelbooking.auth.dto.AuthDtos.OtpVerifyRequest;
import com.hotelbooking.auth.dto.AuthDtos.RefreshRequest;
import com.hotelbooking.auth.dto.AuthDtos.RegisterRequest;
import com.hotelbooking.auth.dto.AuthDtos.ResetPasswordRequest;
import com.hotelbooking.auth.dto.AuthResponse;
import com.hotelbooking.auth.service.AccountService;
import com.hotelbooking.auth.service.AuthErrors;
import com.hotelbooking.auth.service.AuthService;
import com.hotelbooking.auth.service.ClientInfo;
import com.hotelbooking.auth.service.RateLimiter;
import com.hotelbooking.auth.config.AuthProperties;
import com.hotelbooking.common.security.CurrentUser;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.Duration;

@Tag(name = "Authentication")
@Validated
@RestController
@RequestMapping("/api/auth")
@RequiredArgsConstructor
public class AuthController {

    private final AuthService authService;
    private final AccountService accountService;
    private final RateLimiter rateLimiter;
    private final AuthProperties properties;

    @Operation(summary = "Register a local account; a verification e-mail is sent")
    @PostMapping("/register")
    public ResponseEntity<MessageResponse> register(@Valid @RequestBody RegisterRequest request, HttpServletRequest http) {
        ClientInfo client = ClientInfo.from(http);
        if (!rateLimiter.tryAcquire("register:ip:" + client.ip(), properties.getRateLimit().getRegisterPerIpPerHour(), Duration.ofHours(1))) {
            throw AuthErrors.tooManyRequests();
        }
        accountService.register(request.email(), request.password(), client);
        return ResponseEntity.status(HttpStatus.CREATED).body(new MessageResponse("REGISTERED_VERIFY_EMAIL"));
    }

    @Operation(summary = "Password login. 403 OTP_REQUIRED returns a challengeId when step-up is needed")
    @PostMapping("/login")
    public AuthResponse login(@Valid @RequestBody LoginRequest request, HttpServletRequest http) {
        return authService.login(request.email(), request.password(), ClientInfo.from(http));
    }

    @PostMapping("/verify-otp")
    public AuthResponse verifyOtp(@Valid @RequestBody OtpVerifyRequest request, HttpServletRequest http) {
        return authService.verifyOtp(request.email(), request.challengeId(), request.otp(), ClientInfo.from(http));
    }

    @PostMapping("/resend-otp")
    public MessageResponse resendOtp(@Valid @RequestBody OtpResendRequest request, HttpServletRequest http) {
        authService.resendOtp(request.email(), request.challengeId(), ClientInfo.from(http));
        return new MessageResponse("OTP_SENT");
    }

    @PostMapping("/refresh")
    public AuthResponse refresh(@Valid @RequestBody RefreshRequest request, HttpServletRequest http) {
        return authService.refresh(request.refreshToken(), ClientInfo.from(http));
    }

    @Operation(summary = "Logout the authenticated user (current refresh-token family, or all sessions)")
    @PostMapping("/logout")
    public MessageResponse logout(@Valid @RequestBody(required = false) LogoutRequest request, HttpServletRequest http) {
        LogoutRequest body = request == null ? new LogoutRequest(null, false) : request;
        authService.logout(CurrentUser.id(), body.refreshToken(), body.logoutEverywhere(), ClientInfo.from(http));
        return new MessageResponse("LOGOUT_SUCCESS");
    }

    @PostMapping("/forgot-password")
    public ResponseEntity<MessageResponse> forgotPassword(@Valid @RequestBody ForgotPasswordRequest request, HttpServletRequest http) {
        ClientInfo client = ClientInfo.from(http);
        if (!rateLimiter.tryAcquire("forgot:email:" + AuthService.normalize(request.email()),
                properties.getRateLimit().getPasswordResetPerEmailPerHour(), Duration.ofHours(1))
                || !rateLimiter.tryAcquire("forgot:ip:" + client.ip(), properties.getRateLimit().getLoginPerIp(), Duration.ofHours(1))) {
            throw AuthErrors.tooManyRequests();
        }
        accountService.forgotPassword(request.email(), client);
        return ResponseEntity.accepted().body(new MessageResponse("IF_THE_ACCOUNT_EXISTS_AN_EMAIL_WAS_SENT"));
    }

    @PostMapping("/reset-password")
    public MessageResponse resetPassword(@Valid @RequestBody ResetPasswordRequest request, HttpServletRequest http) {
        accountService.resetPassword(request.token(), request.newPassword(), ClientInfo.from(http));
        return new MessageResponse("PASSWORD_RESET");
    }

    @GetMapping("/verify-email")
    public MessageResponse verifyEmail(@RequestParam("token") @NotBlank @Size(max = 256) String token, HttpServletRequest http) {
        accountService.verifyEmail(token, ClientInfo.from(http));
        return new MessageResponse("EMAIL_VERIFIED");
    }
}
