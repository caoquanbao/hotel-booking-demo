package com.hotelbooking.renter.repository;

import com.hotelbooking.renter.entity.HotelPayout;
import org.springframework.data.jpa.repository.JpaRepository;

public interface HotelPayoutRepository extends JpaRepository<HotelPayout, Long> {
}
