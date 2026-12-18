package com.hotelbooking.booking.review;

import com.hotelbooking.booking.booking.BookingRepository;
import com.hotelbooking.booking.booking.BookingStatus;
import com.hotelbooking.booking.catalog.CatalogEvents;
import com.hotelbooking.booking.catalog.HotelRepository;
import com.hotelbooking.common.web.ApiException;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;

@Service
@RequiredArgsConstructor
public class ReviewService {

    private final ReviewRepository reviews;
    private final ReviewerProfiles profiles;
    private final BookingRepository bookings;
    private final HotelRepository hotels;
    private final TrustScoreService trustScoreService;
    private final FraudDetectionService fraudDetectionService;
    private final RatingAggregator ratingAggregator;
    private final CatalogEvents catalogEvents;

    public record CreateReviewResponse(Long reviewId, Long hotelId, Integer starRating, Double trustScore, Double weight,
                                       Double hotelRating, Integer hotelReviewCount) {
    }

    @Transactional
    public CreateReviewResponse saveReview(long hotelId, int star, String text, long userId, String email, String ipAddress) {
        if (!hotels.existsById(hotelId)) {
            throw ApiException.notFound("HOTEL_NOT_FOUND", "Hotel not found: " + hotelId);
        }
        profiles.ensure(userId, email);
        ReviewerProfiles.Profile user = profiles.find(userId).orElseThrow();
        boolean verifiedStay = bookings.existsByUserIdAndHotelIdAndStatusIn(userId, hotelId, BookingStatus.successful());

        Instant now = Instant.now();
        double baseTrust = trustScoreService.calculateTrustScore(user, text, now);
        double trust = fraudDetectionService.applySpamPenalties(baseTrust, user, hotelId, text, ipAddress, now);
        double weight = trustScoreService.convertTrustToWeight(trust);

        Review review = new Review();
        review.setHotelId(hotelId);
        review.setUserId(userId);
        review.setStarRating(star);
        review.setReviewText(text);
        review.setTrustScore(trust);
        review.setWeight(weight);
        review.setIpAddress(ipAddress);
        review.setVerifiedStay(verifiedStay);
        review.setCreatedAt(now);
        Review saved = reviews.save(review);

        profiles.increment(userId, ReviewerProfiles.Counter.REVIEW_COUNT);
        RatingAggregator.Summary summary = ratingAggregator.add(hotelId, star, weight);
        catalogEvents.ratingUpdated(hotelId, summary.rating(), summary.reviewCount());
        return new CreateReviewResponse(saved.getId(), hotelId, star, trust, weight, summary.rating(), summary.reviewCount());
    }
}
