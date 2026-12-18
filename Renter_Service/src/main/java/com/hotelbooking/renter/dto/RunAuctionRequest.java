package com.hotelbooking.renter.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import lombok.Data;

import java.util.List;

@Data
public class RunAuctionRequest {
    @NotBlank
    private String city;

    private Integer topN;

    @Valid
    @NotEmpty
    private List<AuctionCandidateInput> candidateCampaigns;
}
