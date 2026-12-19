package com.hotelbooking.renter.ads;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

public final class AdsDtos {

    private AdsDtos() {
    }

    /** {@code trustScore} is accepted for backward compatibility and ignored: quality comes from the hotel's rating. */
    public record AuctionCandidateInput(@NotNull Long campaignId, Double trustScore) {
    }

    public record RunAuctionRequest(@NotBlank @Size(max = 128) String city, Integer topN,
                                    @Valid @Size(max = 200) List<AuctionCandidateInput> candidateCampaigns) {
    }

    public record AuctionResultItem(String impressionId, Long campaignId, Long hotelId, int slot, double adRank,
                                    BigDecimal finalPrice) {
    }

    /** Only the impression token is trusted; price, campaign and hotel come from the server-side impression. */
    public record RegisterClickRequest(@NotBlank @Size(max = 36) String impressionId) {
    }

    public record ClickResult(String impressionId, Long campaignId, boolean charged, BigDecimal amount, boolean duplicate) {
    }

    /** {@code totalBudget} is optional: when absent the campaign is prepaid with one daily budget (original behaviour). */
    public record CreateCampaignRequest(@NotNull Long hotelId, @NotNull BigDecimal bidPrice, @NotNull BigDecimal dailyBudget,
                                        @NotNull Instant startTime, @NotNull Instant endTime, BigDecimal totalBudget) {
    }

    /** remainingBudget = wallet balance (whole campaign); dailyRemaining = what may still be spent today. */
    public record CampaignResponse(Long id, Long hotelId, BigDecimal bidPrice, BigDecimal dailyBudget, String status,
                                   Instant startTime, Instant endTime, BigDecimal remainingBudget, BigDecimal totalBudget,
                                   java.time.LocalDate businessDay, BigDecimal spentToday, BigDecimal dailyRemaining) {
    }

    public record LedgerEntry(String entryType, BigDecimal amount, BigDecimal balanceAfter, String reference, Instant createdAt) {
    }

    public record WalletResponse(Long campaignId, BigDecimal balance, BigDecimal spentTotal, List<LedgerEntry> ledger) {
    }

    public record AuctionStats(String city, BigDecimal avgBid, BigDecimal p50Bid, BigDecimal p75Bid, BigDecimal p90Bid,
                               double avgCtr, Instant updatedAt) {
    }

    public record BidSuggestionResponse(String avgBid, String recommendedTop3, String recommendedTop1,
                                        Integer estimatedImpressions, Integer estimatedClicks) {
    }
}
