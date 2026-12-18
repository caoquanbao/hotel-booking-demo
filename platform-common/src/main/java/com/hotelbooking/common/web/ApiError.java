package com.hotelbooking.common.web;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.time.Instant;
import java.util.Map;

/**
 * Uniform error body returned by every Spring service.
 * {@code code} is a stable machine-readable identifier, {@code message} is safe for end users
 * (never an internal exception message for 5xx).
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record ApiError(
        Instant timestamp,
        int status,
        String code,
        String message,
        String path,
        String correlationId,
        Map<String, Object> details
) {
}
