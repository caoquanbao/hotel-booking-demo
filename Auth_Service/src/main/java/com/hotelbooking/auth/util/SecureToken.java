package com.hotelbooking.auth.util;

import java.security.SecureRandom;
import java.util.Base64;

public final class SecureToken {

    private static final SecureRandom RANDOM = new SecureRandom();

    private SecureToken() {
    }

    /** 256-bit random, URL-safe. */
    public static String generate() {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }
}
