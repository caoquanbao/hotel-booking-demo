package com.hotelbooking.renter.kyc;

/** Bank account name lookup (e.g. VietQR / NAPAS). No real provider is integrated yet. */
public interface BankVerificationClient {

    record Result(boolean valid, String accountName) {
    }

    Result verifyAccount(String bankCode, String accountNumber);
}
