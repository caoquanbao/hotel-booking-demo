package com.hotelbooking.auth;

import com.hotelbooking.auth.dev.DevSeedRunner;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.DefaultApplicationArguments;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

import static org.assertj.core.api.Assertions.assertThat;

/** The dev profile seeds the demo accounts idempotently and never overwrites a changed account. */
@SpringBootTest
@ActiveProfiles({"test", "dev"})
@Import(TestInfrastructure.class)
class DevSeedIntegrationTest {

    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    DevSeedRunner runner;

    @Test
    void seedsDemoAccountsOnceWithoutResettingThem() {
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM users WHERE id BETWEEN 1 AND 7", Integer.class)).isEqualTo(7);
        assertThat(jdbc.queryForObject("SELECT role FROM users WHERE id=7", String.class)).isEqualTo("ADMIN");
        assertThat(jdbc.queryForObject("SELECT auth_status FROM users WHERE id=4", String.class)).isEqualTo("OTP_REQUIRED");

        jdbc.update("UPDATE users SET password_hash='changed' WHERE id=1");
        ApplicationArguments args = new DefaultApplicationArguments();
        runner.run(args);
        assertThat(jdbc.queryForObject("SELECT password_hash FROM users WHERE id=1", String.class)).isEqualTo("changed");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM users WHERE id BETWEEN 1 AND 7", Integer.class)).isEqualTo(7);
    }
}
