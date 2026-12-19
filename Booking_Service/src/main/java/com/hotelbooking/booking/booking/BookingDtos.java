package com.hotelbooking.booking.booking;

import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;

public final class BookingDtos {

    private BookingDtos() {
    }

    /**
     * {@code customerEmail} is accepted for backward compatibility but ignored: notifications go to the account e-mail
     * from the access token (AUDIT SEC-19).
     */
    public record CreateBookingRequest(
            @NotNull Long hotelId,
            @NotNull Long roomTypeId,
            @NotNull LocalDate checkIn,
            @NotNull LocalDate checkOut,
            @NotNull @Min(1) @Max(100) Integer rooms,
            @NotNull @Min(1) @Max(400) Integer guestCount,
            String paymentMethod,
            String customerEmail) {
    }

    /** Field names kept from the original API (including the snake_case price fields). */
    public record CreateBookingResponse(
            Long bookingId,
            String status,
            BigDecimal totalAmount,
            @JsonProperty("base_price") Long basePrice,
            @JsonProperty("promotion_discount") Long promotionDiscount,
            @JsonProperty("tier_discount") Long tierDiscount,
            @JsonProperty("final_price") Long finalPrice,
            Long commission,
            @JsonProperty("hotel_payout") Long hotelPayout,
            String currency,
            String paymentProvider,
            String paymentOrderId,
            String paymentUrl,
            Instant holdExpiresAt) {
    }

    /** Refund fields are null when nothing was paid (PENDING_PAYMENT cancellation). */
    public record CancelBookingResponse(Long bookingId, String status, boolean inventoryRestored, boolean refundRequired,
                                        Integer refundPercent, BigDecimal refundAmount, BigDecimal retainedAmount,
                                        String refundPolicyRule) {
    }

    public record ApiSuccessResponse<T>(boolean success, String message, T data) {
    }

    public record CustomerBookingSummary(Long bookingId, Long hotelId, Long roomTypeId, LocalDate checkIn, LocalDate checkOut,
                                         int rooms, int guestCount, String status, BigDecimal totalAmount, String currency,
                                         Instant holdExpiresAt, Instant createdAt) {
    }

    public record PaymentSessionResponse(Long bookingId, String paymentProvider, String paymentOrderId, String paymentUrl,
                                         Instant holdExpiresAt) {
    }
}
