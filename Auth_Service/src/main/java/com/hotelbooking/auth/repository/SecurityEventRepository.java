package com.hotelbooking.auth.repository;

import com.hotelbooking.auth.entity.SecurityEvent;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

@Repository
public interface SecurityEventRepository
        extends JpaRepository<SecurityEvent, Long> {
}