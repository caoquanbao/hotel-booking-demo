package com.hotelbooking.renter.ads;

import java.math.BigDecimal;
import java.math.RoundingMode;

/**
 * Pure functions of the ad auction (unit tested). Ranking keeps the original model, adRank = normBid × quality, with a
 * logistic bid normalisation around the city's median bid. Pricing is a generalised second-price auction expressed in
 * money: the winner pays the smallest bid that would still keep its adRank at or above the next ad's adRank, clamped to
 * [floor, own effective bid]. The original code returned that threshold in normalised units (always &lt; 1 VND), so every
 * click was charged the floor price.
 */
public final class AuctionPricing {

    private AuctionPricing() {
    }

    public static double normBid(double bid, double medianBid, double k) {
        return 1d / (1d + Math.exp(-k * (bid - medianBid)));
    }

    /** Quality in [0.1, 1] from the hotel's weighted rating (1..5); unrated hotels get a neutral prior. */
    public static double quality(double rating, int reviewCount, double unratedRating) {
        double r = reviewCount > 0 ? rating : unratedRating;
        return Math.max(0.1d, Math.min(1d, r / 5d));
    }

    /**
     * @param nextAdRank adRank of the next ad in the result list (0 when the winner is last: it pays the reserve price)
     */
    public static BigDecimal clickPrice(double nextAdRank, double winnerQuality, BigDecimal winnerEffectiveBid,
                                        double medianBid, double k, BigDecimal floor) {
        BigDecimal price;
        double threshold = nextAdRank / winnerQuality;   // normBid the winner needs to keep its position
        if (nextAdRank <= 0d || threshold <= 0d) {
            price = floor;
        } else if (threshold >= 1d) {
            price = winnerEffectiveBid;
        } else {
            double bid = medianBid + Math.log(threshold / (1d - threshold)) / k;   // inverse of normBid
            price = Double.isFinite(bid) ? BigDecimal.valueOf(bid).setScale(0, RoundingMode.CEILING) : winnerEffectiveBid;
        }
        if (price.compareTo(floor) < 0) {
            price = floor;
        }
        if (price.compareTo(winnerEffectiveBid) > 0) {
            price = winnerEffectiveBid;
        }
        return price.setScale(2, RoundingMode.HALF_UP);
    }
}
