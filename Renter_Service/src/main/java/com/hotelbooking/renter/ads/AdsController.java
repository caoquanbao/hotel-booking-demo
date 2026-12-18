package com.hotelbooking.renter.ads;

import jakarta.validation.Valid;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
public class AdsController {

    private final CampaignService campaigns;
    private final AuctionService auction;
    private final ClickService clicks;
    private final AdsStatsService stats;

    public AdsController(CampaignService campaigns, AuctionService auction, ClickService clicks, AdsStatsService stats) {
        this.campaigns = campaigns;
        this.auction = auction;
        this.clicks = clicks;
        this.stats = stats;
    }

    @PostMapping("/ads/campaigns")
    public AdsDtos.CampaignResponse create(@Valid @RequestBody AdsDtos.CreateCampaignRequest request) {
        return campaigns.create(request);
    }

    @PostMapping("/ads/campaigns/{campaignId}/pause")
    public ResponseEntity<Void> pause(@PathVariable long campaignId) {
        campaigns.pause(campaignId);
        return ResponseEntity.ok().build();
    }

    @GetMapping("/ads/campaigns/active")
    public List<AdsDtos.CampaignResponse> active() {
        return campaigns.active();
    }

    @GetMapping("/ads/campaigns/{campaignId}/wallet")
    public AdsDtos.WalletResponse wallet(@PathVariable long campaignId) {
        return campaigns.wallet(campaignId);
    }

    @PostMapping("/ads/auction/run")
    public List<AdsDtos.AuctionResultItem> run(@Valid @RequestBody AdsDtos.RunAuctionRequest request) {
        return auction.run(request);
    }

    @PostMapping("/ads/click")
    public AdsDtos.ClickResult click(@Valid @RequestBody AdsDtos.RegisterClickRequest request) {
        return clicks.click(request.impressionId());
    }

    @GetMapping("/ads/bid-suggestion")
    public AdsDtos.BidSuggestionResponse suggestion(@RequestParam("city") String city) {
        return stats.bidSuggestion(city);
    }

    @PostMapping("/ads/analytics/aggregate")
    public AdsDtos.AuctionStats aggregate(@RequestParam("city") String city) {
        return stats.aggregate(city);
    }
}
