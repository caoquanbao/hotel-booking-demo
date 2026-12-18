package com.hotelbooking.renter.client;

public interface BankVerificationClient {
    BankVerificationResult verifyAccount(String bankCode, String accountNumber);
}
