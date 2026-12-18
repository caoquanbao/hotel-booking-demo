package com.hotelbooking.booking.dto;

public record CancelBookingResponse(
        Long bookingId,
        String status,
        boolean inventoryRestored
) {
}
