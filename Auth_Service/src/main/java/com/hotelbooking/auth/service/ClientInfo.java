package com.hotelbooking.auth.service;

import jakarta.servlet.http.HttpServletRequest;

/** Caller metadata used for rate limiting and the audit trail. */
public record ClientInfo(String ip, String userAgent) {

    public static ClientInfo from(HttpServletRequest request) {
        String ua = request.getHeader("User-Agent");
        if (ua != null && ua.length() > 255) {
            ua = ua.substring(0, 255);
        }
        return new ClientInfo(request.getRemoteAddr(), ua);
    }
}
