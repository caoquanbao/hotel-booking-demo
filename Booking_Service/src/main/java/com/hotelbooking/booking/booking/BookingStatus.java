package com.hotelbooking.booking.booking;

import java.util.EnumSet;
import java.util.Set;

/**
 * PENDING_PAYMENT holds inventory; CONFIRMED holds inventory and is paid; COMPLETED is a finished stay (payout
 * eligible). CANCELLED, EXPIRED and PAYMENT_FAILED released their inventory. Legacy PAID was migrated to CONFIRMED.
 */
public enum BookingStatus {
    PENDING_PAYMENT, CONFIRMED, CANCELLED, COMPLETED, EXPIRED, PAYMENT_FAILED;

    /** Statuses that count as a successful (paid) booking, e.g. for verified-stay and popularity. */
    public static Set<BookingStatus> successful() {
        return EnumSet.of(CONFIRMED, COMPLETED);
    }
}
