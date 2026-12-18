package com.hotelbooking.renter.repository;

import com.hotelbooking.renter.entity.PayoutBooking;
import org.springframework.data.jpa.repository.JpaRepository;

public interface PayoutBookingRepository extends JpaRepository<PayoutBooking, Long> {
    boolean existsByBookingId(Long bookingId);
}
