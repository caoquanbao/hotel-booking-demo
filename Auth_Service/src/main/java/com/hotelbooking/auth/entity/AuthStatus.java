package com.hotelbooking.auth.entity;

/** NORMAL: password login. OTP_REQUIRED: step-up OTP after repeated password failures. */
public enum AuthStatus {
    NORMAL,
    OTP_REQUIRED
}
