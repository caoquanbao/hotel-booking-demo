package com.hotelbooking.booking.dto;

import lombok.Builder;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDate;

@Data
@Builder
public class BookingNotificationRequest {
    private Long bookingId;
    private Long hotelId;
    private String guestName;
    private LocalDate checkIn;
    private LocalDate checkOut;
    private String roomType;
    private BigDecimal totalPrice;
}
