package com.hotelbooking.renter.controller;

import com.hotelbooking.renter.dto.AuctionResultItem;
import com.hotelbooking.renter.dto.RunAuctionRequest;
import com.hotelbooking.renter.service.AdsAuctionService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/ads/auction")
@RequiredArgsConstructor
public class AdsAuctionController {

    private final AdsAuctionService adsAuctionService;

    @PostMapping("/run")
    public ResponseEntity<List<AuctionResultItem>> run(@Valid @RequestBody RunAuctionRequest request) {
        List<AuctionResultItem> result = adsAuctionService.runAuction(
                request.getCandidateCampaigns(),
                request.getCity(),
                request.getTopN()
        );
        return ResponseEntity.ok(result);
    }
}
