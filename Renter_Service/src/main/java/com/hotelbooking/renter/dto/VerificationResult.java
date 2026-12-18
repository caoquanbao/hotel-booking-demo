package com.hotelbooking.renter.dto;

import com.hotelbooking.renter.entity.VerificationStatus;
import lombok.Builder;
import lombok.Data;

@Data
@Builder
public class VerificationResult {
    private VerificationStatus status;
    private String accountHolderName;
}
