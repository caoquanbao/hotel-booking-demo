package com.hotelbooking.auth.controller;

import com.hotelbooking.auth.dto.AuthResponse;
import com.hotelbooking.auth.dto.LoginRequest;
import com.hotelbooking.auth.dto.OtpResendRequest;
import com.hotelbooking.auth.dto.OtpVerifyRequest;
import com.hotelbooking.auth.dto.RefreshRequest;
import com.hotelbooking.auth.entity.User;
import com.hotelbooking.auth.exception.ResourceNotFoundException;
import com.hotelbooking.auth.repository.UserRepository;
import com.hotelbooking.auth.service.AuthService;

import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/auth")
@RequiredArgsConstructor
public class AuthController {

    private final AuthService authService;
    private final UserRepository userRepository;

    // =========================================================
    // LOGIN
    // =========================================================

    @PostMapping("/login")
    public ResponseEntity<?> login(@RequestBody LoginRequest req,
                                   HttpServletRequest http) {

        String ip = http.getRemoteAddr();
        String userAgent = http.getHeader("User-Agent");

        AuthResponse response = authService.login(req, ip, userAgent);
        return ResponseEntity.ok(response);
    }

    // =========================================================
    // VERIFY OTP
    // =========================================================

    @PostMapping("/verify-otp")
    public ResponseEntity<?> verifyOtp(@RequestBody OtpVerifyRequest request,
                                       HttpServletRequest http) {

        AuthResponse response = authService.verifyOtp(
                request,
                http.getRemoteAddr(),
                http.getHeader("User-Agent")
        );

        return ResponseEntity.ok(response);
    }

    // =========================================================
    // RESEND OTP
    // =========================================================

    @PostMapping("/resend-otp")
    public ResponseEntity<?> resendOtp(@RequestBody OtpResendRequest request,
                                       HttpServletRequest http) {

        authService.resendOtp(
                request,
                http.getRemoteAddr(),
                http.getHeader("User-Agent")
        );

        return ResponseEntity.ok(new SuccessResponse("OTP_SENT"));
    }

    // =========================================================
    // REFRESH
    // =========================================================

    @PostMapping("/refresh")
    public ResponseEntity<?> refresh(@RequestBody RefreshRequest request) {

        AuthResponse response = authService.refresh(request);
        return ResponseEntity.ok(response);
    }

    // =========================================================
    // LOGOUT
    // =========================================================

    @PostMapping("/logout")
    public ResponseEntity<?> logout(@RequestParam("email") String email) {

        User user = userRepository.findByEmail(email)
                .orElseThrow(() -> new ResourceNotFoundException("Không tìm thấy người dùng"));

        authService.logout(user.getId());

        return ResponseEntity.ok(new SuccessResponse("LOGOUT_SUCCESS"));
    }

    // =========================================================
    // RESPONSE WRAPPERS
    // =========================================================

    public record SuccessResponse(String message) {}
}
