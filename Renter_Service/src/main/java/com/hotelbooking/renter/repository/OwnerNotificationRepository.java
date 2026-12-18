package com.hotelbooking.renter.repository;

import com.hotelbooking.renter.entity.OwnerNotification;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface OwnerNotificationRepository extends JpaRepository<OwnerNotification, Long> {
    boolean existsByBookingId(Long bookingId);
    List<OwnerNotification> findByHotelIdOrderByCreatedAtDesc(Long hotelId);
}
