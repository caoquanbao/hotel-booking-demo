package com.hotelbooking.auth.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.Instant;

@Entity
@Table(name = "users")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class User {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, unique = true)
    private String email;

    /** BCrypt hash; null for Google-only accounts. */
    @Column(name = "password_hash")
    private String passwordHash;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private AuthProvider provider;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private Role role;

    @Column(nullable = false)
    @Builder.Default
    private boolean emailVerified = false;

    private Instant passwordChangedAt;

    /** Embedded in access tokens as {@code tv}; bumping it revokes every outstanding access token of the user. */
    @Column(nullable = false)
    @Builder.Default
    private long tokenVersion = 0L;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    @Builder.Default
    private AuthStatus authStatus = AuthStatus.NORMAL;

    @Column(nullable = false)
    @Builder.Default
    private int failedPasswordAttempts = 0;

    @Column(nullable = false)
    @Builder.Default
    private int failedOtpAttempts = 0;

    private Instant lockUntil;

    private Instant otpCooldownUntil;

    @Column(nullable = false, updatable = false, insertable = false)
    private Instant createdAt;

    @Column(nullable = false, updatable = false, insertable = false)
    private Instant updatedAt;

    @PrePersist
    void normalize() {
        if (email != null) {
            email = email.trim().toLowerCase();
        }
    }

    public boolean isLocked(Instant now) {
        return lockUntil != null && lockUntil.isAfter(now);
    }

    public boolean isInOtpCooldown(Instant now) {
        return otpCooldownUntil != null && otpCooldownUntil.isAfter(now);
    }
}
