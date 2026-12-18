package com.hotelbooking.renter.repository;

import com.hotelbooking.renter.entity.AdsClickLog;
import org.springframework.data.jpa.repository.JpaRepository;

import java.time.Instant;

public interface AdsClickLogRepository extends JpaRepository<AdsClickLog, Long> {
    long countByCampaignIdAndClickTimeAfter(Long campaignId, Instant fromTime);
}
