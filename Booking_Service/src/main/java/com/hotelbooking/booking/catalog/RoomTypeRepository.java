package com.hotelbooking.booking.catalog;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface RoomTypeRepository extends JpaRepository<RoomType, Long> {
    Optional<RoomType> findByIdAndHotelId(Long id, Long hotelId);
    Optional<RoomType> findByHotelIdAndExternalCode(Long hotelId, String externalCode);
    List<RoomType> findByHotelIdIn(Collection<Long> hotelIds);
}
