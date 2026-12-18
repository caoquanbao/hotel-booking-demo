package com.hotelbooking.common.security;

import com.hotelbooking.common.web.ApiError;
import com.hotelbooking.common.web.CorrelationId;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.security.web.access.AccessDeniedHandler;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.time.Instant;

/** Writes 401/403 from the security filter chain in the same {@link ApiError} format as controllers. */
public final class JsonSecurityHandlers {

    private JsonSecurityHandlers() {
    }

    public static AuthenticationEntryPoint entryPoint(JsonMapper mapper) {
        return (request, response, ex) -> write(mapper, request, response, HttpStatus.UNAUTHORIZED, "UNAUTHORIZED", "Authentication is required");
    }

    public static AccessDeniedHandler accessDenied(JsonMapper mapper) {
        return (request, response, ex) -> write(mapper, request, response, HttpStatus.FORBIDDEN, "FORBIDDEN", "You are not allowed to perform this action");
    }

    private static void write(JsonMapper mapper, HttpServletRequest request, HttpServletResponse response,
                              HttpStatus status, String code, String message) throws IOException {
        response.setStatus(status.value());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        mapper.writeValue(response.getOutputStream(), new ApiError(Instant.now(), status.value(), code, message,
                request.getRequestURI(), CorrelationId.current(), null));
    }
}
