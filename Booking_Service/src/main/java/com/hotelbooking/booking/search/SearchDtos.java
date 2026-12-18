package com.hotelbooking.booking.search;

import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;
import java.time.LocalDate;

public final class SearchDtos {

    private SearchDtos() {
    }

    /** Same fields as the original request plus optional paging (page 0-based, size default 50, max 100). */
    public record SearchRequest(
            @Size(max = 100) String location,
            @NotNull LocalDate checkIn,
            @NotNull LocalDate checkOut,
            @Min(1) @Max(100) Integer rooms,
            @Min(1) Integer guestCount,
            @PositiveOrZero Double userBudget,
            @DecimalMin("-90") @DecimalMax("90") Double userSearchLat,
            @DecimalMin("-180") @DecimalMax("180") Double userSearchLng,
            @Min(0) @Max(1000) Integer page,
            @Min(1) @Max(100) Integer size) {
    }

    /** Same shape as the original response item. */
    public record SearchResult(Long hotelId, String hotelName, String location, Long roomTypeId, String roomTypeName,
                               int roomsRequested, boolean available, BigDecimal estimatedTotal, LocalDate checkIn,
                               LocalDate checkOut) {
    }
}
