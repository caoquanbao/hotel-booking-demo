package com.hotelbooking.renter.controller;

import com.hotelbooking.renter.entity.AdsAuctionStats;
import com.hotelbooking.renter.service.AdsAnalyticsService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/ads/analytics")
@RequiredArgsConstructor
public class AdsAnalyticsController {

    private final AdsAnalyticsService adsAnalyticsService;

    @PostMapping("/aggregate")
    public ResponseEntity<AdsAuctionStats> aggregate(@RequestParam("city") String city) {
        return ResponseEntity.ok(adsAnalyticsService.aggregateStats(city));
    }
}
