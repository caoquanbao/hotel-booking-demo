package com.hotelbooking.booking.dto;

public record ApiSuccessResponse<T>(
        boolean success,
        String message,
        T data
) {
}
