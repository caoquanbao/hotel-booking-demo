package com.hotelbooking.auth.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.Instant;

/** One OTP challenge, created only after a correct password. Bound to a random challenge id. */
@Entity
@Table(name = "login_otps")
@Getter
@Setter
@NoArgsConstructor
public class LoginOtp {

    public static final String PURPOSE_LOGIN = "LOGIN_CHALLENGE";

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "user_id")
    private User user;

    @Column(nullable = false, unique = true, length = 64)
    private String challengeHash;

    @Column(nullable = false, length = 64)
    private String otpHash;

    @Column(nullable = false, length = 32)
    private String purpose = PURPOSE_LOGIN;

    @Column(nullable = false)
    private Instant expiresAt;

    private Instant usedAt;

    private Instant invalidatedAt;

    @Column(nullable = false)
    private int failedAttempts;

    @Column(nullable = false)
    private Instant lastSentAt;

    @Column(nullable = false)
    private int sendCount = 1;

    @Column(nullable = false, updatable = false)
    private Instant createdAt;

    public boolean isActive(Instant now) {
        return usedAt == null && invalidatedAt == null && expiresAt.isAfter(now);
    }
}
