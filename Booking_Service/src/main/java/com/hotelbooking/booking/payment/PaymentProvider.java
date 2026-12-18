package com.hotelbooking.booking.payment;

import com.hotelbooking.common.web.ApiException;

import java.util.Locale;

public enum PaymentProvider {
    MOMO, VNPAY;

    /** Default MOMO when absent (existing behaviour). */
    public static PaymentProvider parse(String raw) {
        if (raw == null || raw.isBlank()) {
            return MOMO;
        }
        try {
            return valueOf(raw.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            throw ApiException.badRequest("UNSUPPORTED_PAYMENT_METHOD", "Unsupported payment method: " + raw);
        }
    }
}
