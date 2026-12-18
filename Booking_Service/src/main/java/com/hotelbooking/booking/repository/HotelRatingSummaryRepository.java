package com.hotelbooking.booking.repository;

import com.hotelbooking.booking.entity.HotelRatingSummary;
import org.springframework.data.jpa.repository.JpaRepository;

public interface HotelRatingSummaryRepository extends JpaRepository<HotelRatingSummary, Long> {
}
