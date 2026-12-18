package com.hotelbooking.auth.config;

import org.springframework.beans.factory.InitializingBean;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

/** Refuses to start under {@code prod} with development-only settings. */
@Component
@Profile("prod")
public class ProductionSafetyGuard implements InitializingBean {

    private final AuthProperties properties;

    public ProductionSafetyGuard(AuthProperties properties) {
        this.properties = properties;
    }

    @Override
    public void afterPropertiesSet() {
        if (properties.getJwt().isGenerateKeyIfMissing()) {
            throw new IllegalStateException("auth.jwt.generate-key-if-missing must be false in prod: configure JWT_PRIVATE_KEY_PEM/JWT_PUBLIC_KEY_PEM");
        }
        if (properties.getDevSeed().isEnabled()) {
            throw new IllegalStateException("auth.dev-seed.enabled must be false in prod");
        }
    }
}
