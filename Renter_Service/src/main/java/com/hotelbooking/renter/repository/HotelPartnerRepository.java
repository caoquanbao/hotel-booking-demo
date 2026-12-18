package com.hotelbooking.renter.repository;

import com.hotelbooking.renter.entity.HotelPartner;
import org.springframework.data.jpa.repository.JpaRepository;

public interface HotelPartnerRepository extends JpaRepository<HotelPartner, Long> {
    boolean existsByHotelId(String hotelId);
}
