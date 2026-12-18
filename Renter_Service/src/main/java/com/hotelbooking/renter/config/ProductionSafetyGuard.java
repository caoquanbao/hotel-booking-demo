package com.hotelbooking.renter.config;

import org.springframework.beans.factory.InitializingBean;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

/** Refuses to start under prod with simulators enabled (no fake bank transfers or fake bank-account checks). */
@Component
@Profile("prod")
public class ProductionSafetyGuard implements InitializingBean {

    private final RenterProperties properties;

    public ProductionSafetyGuard(RenterProperties properties) {
        this.properties = properties;
    }

    @Override
    public void afterPropertiesSet() {
        check(properties);
    }

    public static void check(RenterProperties p) {
        if (p.getPayout().getTransferMode() == RenterProperties.Payout.TransferMode.SIMULATED) {
            throw new IllegalStateException("renter.payout.transfer-mode=SIMULATED is not allowed in prod");
        }
        if (p.getKyc().getBankVerificationMode() == RenterProperties.Kyc.BankVerificationMode.MOCK) {
            throw new IllegalStateException("renter.kyc.bank-verification-mode=MOCK is not allowed in prod");
        }
        if (p.getKyc().getEncryptionKey() == null || p.getKyc().getEncryptionKey().isBlank()) {
            throw new IllegalStateException("KYC_ENCRYPTION_KEY must be configured in prod");
        }
    }
}
