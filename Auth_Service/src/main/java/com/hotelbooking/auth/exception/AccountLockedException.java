package com.hotelbooking.auth.exception;

import org.springframework.http.HttpStatus;

public class AccountLockedException extends AuthException {

    public AccountLockedException() {
        super(
                "ACCOUNT_LOCKED",
                "Tài khoản đang bị khóa tạm thời",
                HttpStatus.LOCKED
        );
    }
}
