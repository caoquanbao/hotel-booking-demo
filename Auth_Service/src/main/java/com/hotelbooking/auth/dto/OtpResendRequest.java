package com.hotelbooking.auth.dto;

import lombok.Getter;
import lombok.Setter;

@Getter
@Setter
public class OtpResendRequest {

    private String email;
}