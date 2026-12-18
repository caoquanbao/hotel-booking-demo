package com.hotelbooking.booking.review;

import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.List;

public interface ReviewRepository extends JpaRepository<Review, Long> {

    long countByUserIdAndCreatedAtAfter(long userId, Instant createdAt);

    long countByIpAddressAndCreatedAtAfter(String ipAddress, Instant createdAt);

    @Query("select r.reviewText from Review r where r.userId = :userId and r.hotelId = :hotelId order by r.createdAt desc")
    List<String> findRecentReviewTexts(@Param("userId") long userId, @Param("hotelId") long hotelId, Pageable pageable);
}
