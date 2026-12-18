package com.hotelbooking.renter.repository;

import com.hotelbooking.renter.entity.HotelRoomType;
import org.springframework.data.jpa.repository.JpaRepository;

public interface HotelRoomTypeRepository extends JpaRepository<HotelRoomType, Long> {
    boolean existsByHotelIdAndRoomTypeId(String hotelId, String roomTypeId);
}
