package com.hotelbooking.common.security;

import org.springframework.security.authentication.AuthenticationCredentialsNotFoundException;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;

/** Access to the authenticated end user taken from the validated JWT (never from request parameters). */
public final class CurrentUser {

    private CurrentUser() {
    }

    public static Jwt jwt() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication instanceof JwtAuthenticationToken token) {
            return token.getToken();
        }
        throw new AuthenticationCredentialsNotFoundException("No authenticated user");
    }

    public static long id() {
        String subject = jwt().getSubject();
        try {
            return Long.parseLong(subject);
        } catch (NumberFormatException ex) {
            throw new AuthenticationCredentialsNotFoundException("Token subject is not a user id");
        }
    }

    public static String email() {
        return jwt().getClaimAsString(JwtSupport.EMAIL_CLAIM);
    }

    public static boolean hasRole(String role) {
        var roles = jwt().getClaimAsStringList(JwtSupport.ROLES_CLAIM);
        return roles != null && roles.contains(role);
    }
}
