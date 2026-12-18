package com.hotelbooking.auth.dev;

import com.hotelbooking.auth.config.AuthProperties;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * Demo accounts for local development only: active only under the {@code dev} profile AND
 * {@code auth.dev-seed.enabled=true}. Ids are fixed so the other services' seed data (hotel owners) line up.
 * Idempotent (INSERT IGNORE); never logs the password.
 */
@Slf4j
@Component
@Profile("dev")
@ConditionalOnProperty(prefix = "auth.dev-seed", name = "enabled", havingValue = "true")
@RequiredArgsConstructor
public class DevSeedRunner implements ApplicationRunner {

    record SeedUser(long id, String email, String role, boolean verified, String authStatus) {
    }

    static final List<SeedUser> USERS = List.of(
            new SeedUser(1, "normal@test.com", "USER", true, "NORMAL"),
            new SeedUser(2, "user2@test.com", "USER", true, "NORMAL"),
            new SeedUser(3, "unverified@test.com", "USER", false, "NORMAL"),
            new SeedUser(4, "otp@test.com", "USER", true, "OTP_REQUIRED"),
            new SeedUser(5, "owner@test.com", "OWNER", true, "NORMAL"),
            new SeedUser(6, "owner2@test.com", "OWNER", true, "NORMAL"),
            new SeedUser(7, "admin@test.com", "ADMIN", true, "NORMAL"));

    private final JdbcTemplate jdbc;
    private final PasswordEncoder passwordEncoder;
    private final AuthProperties properties;

    @Override
    public void run(ApplicationArguments args) {
        String hash = passwordEncoder.encode(properties.getDevSeed().getPassword());
        int inserted = 0;
        for (SeedUser u : USERS) {
            inserted += jdbc.update("""
                    INSERT IGNORE INTO users (id, email, password_hash, provider, role, email_verified, auth_status)
                    VALUES (?, ?, ?, 'LOCAL', ?, ?, ?)""", u.id(), u.email(), hash, u.role(), u.verified(), u.authStatus());
        }
        log.warn("DEV seed: {} demo account(s) inserted ({} total). Do not enable outside local development.", inserted, USERS.size());
    }
}
