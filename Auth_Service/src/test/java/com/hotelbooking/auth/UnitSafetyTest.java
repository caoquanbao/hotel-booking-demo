package com.hotelbooking.auth;

import com.hotelbooking.auth.config.AuthProperties;
import com.hotelbooking.auth.config.ProductionSafetyGuard;
import com.hotelbooking.auth.dev.DevSeedRunner;
import com.hotelbooking.auth.security.PasswordPolicy;
import com.hotelbooking.auth.util.OtpCodes;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.Profile;

import java.util.HashSet;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class UnitSafetyTest {

    @Test
    void prodRefusesEphemeralKeysAndDevSeed() {
        AuthProperties p = new AuthProperties();
        p.getJwt().setGenerateKeyIfMissing(true);
        assertThatThrownBy(() -> new ProductionSafetyGuard(p).afterPropertiesSet()).isInstanceOf(IllegalStateException.class);
        AuthProperties q = new AuthProperties();
        q.getDevSeed().setEnabled(true);
        assertThatThrownBy(() -> new ProductionSafetyGuard(q).afterPropertiesSet()).isInstanceOf(IllegalStateException.class);
        new ProductionSafetyGuard(new AuthProperties()).afterPropertiesSet();
    }

    @Test
    void devSeedIsRestrictedToDevProfile() {
        assertThat(DevSeedRunner.class.getAnnotation(Profile.class).value()).containsExactly("dev");
    }

    @Test
    void passwordPolicy() {
        PasswordPolicy.validate("Str0ng!Passw0rd");
        for (String weak : new String[]{"password", "Sh0rt!", "NoDigits!!", "nouppercase1!", "NoSpecial123", null}) {
            assertThatThrownBy(() -> PasswordPolicy.validate(weak)).as(String.valueOf(weak)).isInstanceOf(com.hotelbooking.common.web.ApiException.class);
        }
    }

    @Test
    void otpCodesAreSixDigitsAndHashesAreKeyedPerUser() {
        Set<String> seen = new HashSet<>();
        for (int i = 0; i < 200; i++) {
            String code = OtpCodes.generate();
            assertThat(code).matches("\\d{6}");
            seen.add(code);
        }
        assertThat(seen.size()).isGreaterThan(150);
        String secret = "x".repeat(32);
        assertThat(OtpCodes.hash("123456", 1L, secret)).isNotEqualTo(OtpCodes.hash("123456", 2L, secret));
        assertThat(OtpCodes.constantTimeEquals("abc", "abc")).isTrue();
        assertThat(OtpCodes.constantTimeEquals("abc", "abd")).isFalse();
    }
}
