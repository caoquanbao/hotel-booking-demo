package com.hotelbooking.booking.payment;

/**
 * PENDING → SUCCEEDED | FAILED | CANCELLED | EXPIRED. SUCCEEDED → REFUND_PENDING when the booking is cancelled after
 * payment, or when money arrives for a booking that already expired/was cancelled (the booking is never revived).
 */
public enum PaymentStatus {
    PENDING, SUCCEEDED, FAILED, CANCELLED, EXPIRED, REFUND_PENDING
}
