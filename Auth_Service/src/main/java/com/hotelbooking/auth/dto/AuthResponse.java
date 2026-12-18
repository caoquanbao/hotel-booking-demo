package com.hotelbooking.auth.dto;

/** Token pair. Field names accessToken/refreshToken are kept from the original API. */
public record AuthResponse(String accessToken, String refreshToken, String tokenType, long expiresIn) {
}
