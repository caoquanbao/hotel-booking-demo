package com.hotelbooking.booking.review;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** Weighted average rating, updated with one atomic upsert per review (no lost updates under concurrency). */
@Component
@RequiredArgsConstructor
public class RatingAggregator {

    public record Summary(double rating, int reviewCount) {
    }

    private final JdbcTemplate jdbc;

    @Transactional(propagation = Propagation.MANDATORY)
    public Summary add(long hotelId, int star, double weight) {
        jdbc.update("""
                INSERT INTO hotel_rating_summary (hotel_id, weighted_sum, weight_sum, rating, review_count)
                VALUES (?, ?, ?, ?, 1) AS new
                ON DUPLICATE KEY UPDATE
                    weighted_sum = hotel_rating_summary.weighted_sum + new.weighted_sum,
                    weight_sum   = hotel_rating_summary.weight_sum + new.weight_sum,
                    rating       = IF(hotel_rating_summary.weight_sum = 0, 0, hotel_rating_summary.weighted_sum / hotel_rating_summary.weight_sum),
                    review_count = hotel_rating_summary.review_count + 1""",
                hotelId, star * weight, weight, weight == 0 ? 0d : (double) star);
        return jdbc.queryForObject("SELECT rating, review_count FROM hotel_rating_summary WHERE hotel_id = ?",
                (rs, i) -> new Summary(rs.getDouble(1), rs.getInt(2)), hotelId);
    }
}
