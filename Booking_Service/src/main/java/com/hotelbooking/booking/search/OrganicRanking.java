package com.hotelbooking.booking.search;

import com.hotelbooking.booking.config.RankingWeights;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/**
 * Organic ranking score (unchanged formulas from the original RankingServiceImpl):
 * trust (rating/5, 0.5 when unrated), popularity log10(bookings+1)/4, distance exp(-0.3 km), price match Gaussian
 * around the user's budget (sigma = 20 % of budget), combined with the configured weights.
 */
@Component
@RequiredArgsConstructor
public class OrganicRanking {

    private final RankingWeights weights;

    public double score(double trustScore, int bookingCount, double distanceKm, double price, double userBudget) {
        return computeOrganicScore(trustScore, bookingCount, distanceKm, price, userBudget);
    }

    double computeOrganicScore(double trustScore, int bookingCount, double distanceKm, double price, double userBudget) {
        double trust = normalizeTrustScore(trustScore);
        double popularity = computePopularityScore(bookingCount);
        double distance = computeDistanceScore(distanceKm);
        double priceMatch = computePriceMatchScore(price, userBudget);

        return (trust * weights.getTrust())
                + (popularity * weights.getPopularity())
                + (distance * weights.getDistance())
                + (priceMatch * weights.getPriceMatch());
    }

    double normalizeTrustScore(double trustScore) {
        if (trustScore <= 0d) {
            return 0.5d;
        }
        return clamp01(trustScore / 5d);
    }

    double computePopularityScore(int bookingCount) {
        int safeCount = Math.max(bookingCount, 0);
        double score = Math.log10(safeCount + 1d) / 4d;
        return clamp01(score);
    }

    double computeDistanceScore(double distanceKm) {
        double safeDistance = Math.max(distanceKm, 0d);
        return clamp01(Math.exp(-0.3d * safeDistance));
    }

    double computePriceMatchScore(double hotelPrice, double userBudget) {
        if (userBudget <= 0d) {
            return 1d;
        }

        double diff = Math.abs(hotelPrice - userBudget);
        double sigma = userBudget * 0.2d;
        if (sigma <= 0d) {
            return 1d;
        }

        double exponent = -((diff * diff) / (2d * sigma * sigma));
        return clamp01(Math.exp(exponent));
    }

    private double clamp01(double value) {
        if (value < 0d) {
            return 0d;
        }
        return Math.min(value, 1d);
    }
}
