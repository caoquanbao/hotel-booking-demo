package com.hotelbooking.renter.kyc;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/**
 * Sandbox behaviour of the original VietQR client: any well-formed bank code/account is accepted with a fixed holder
 * name. Only active with renter.kyc.bank-verification-mode=MOCK, which ProductionSafetyGuard refuses under prod.
 */
@Component
@ConditionalOnProperty(name = "renter.kyc.bank-verification-mode", havingValue = "MOCK")
public class MockBankVerificationClient implements BankVerificationClient {

    @Override
    public Result verifyAccount(String bankCode, String accountNumber) {
        if (bankCode == null || !bankCode.matches("[A-Z]{2,6}") || accountNumber == null || !accountNumber.matches("\\d{8,20}")) {
            return new Result(false, null);
        }
        return new Result(true, "NGUYEN VAN A");
    }
}
