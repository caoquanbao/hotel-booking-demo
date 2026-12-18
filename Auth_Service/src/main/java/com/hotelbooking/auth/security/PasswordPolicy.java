package com.hotelbooking.auth.security;

import com.hotelbooking.auth.service.AuthErrors;

import java.util.regex.Pattern;

/** Password policy applied on registration, reset and change (was defined but never applied before, AUDIT SEC-15). */
public final class PasswordPolicy {

    private static final Pattern POLICY = Pattern.compile("^(?=.*[a-z])(?=.*[A-Z])(?=.*\\d)(?=.*[^A-Za-z0-9]).{8,128}$");

    private PasswordPolicy() {
    }

    public static void validate(String password) {
        if (password == null || !POLICY.matcher(password).matches()) {
            throw AuthErrors.weakPassword();
        }
    }
}
