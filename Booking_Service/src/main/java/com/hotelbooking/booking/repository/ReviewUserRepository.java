package com.hotelbooking.booking.repository;

import com.hotelbooking.booking.entity.ReviewUser;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

public interface ReviewUserRepository extends JpaRepository<ReviewUser, Long> {
    Optional<ReviewUser> findByEmail(String email);
}
