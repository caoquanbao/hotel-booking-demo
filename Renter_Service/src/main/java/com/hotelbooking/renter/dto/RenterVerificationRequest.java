package com.hotelbooking.renter.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import lombok.Data;

@Data
public class RenterVerificationRequest {
    @NotNull
    private Long userId;

    @NotBlank
    private String cccd;

    @NotBlank
    private String mst;

    @NotBlank
    private String bankCode;

    @NotBlank
    private String bankAccount;
}
