package com.hotelbooking.auth.repository;

import com.hotelbooking.auth.entity.LoginOtp;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.Optional;

public interface LoginOtpRepository extends JpaRepository<LoginOtp, Long> {

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select o from LoginOtp o join fetch o.user where o.challengeHash = :hash")
    Optional<LoginOtp> findByChallengeHashForUpdate(@Param("hash") String hash);

    @Query("""
            select o from LoginOtp o
            where o.user.id = :userId and o.usedAt is null and o.invalidatedAt is null and o.expiresAt > :now
            order by o.createdAt desc limit 1
            """)
    Optional<LoginOtp> findLatestActive(@Param("userId") Long userId, @Param("now") Instant now);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("update LoginOtp o set o.invalidatedAt = :now where o.user.id = :userId and o.usedAt is null and o.invalidatedAt is null")
    int invalidateActive(@Param("userId") Long userId, @Param("now") Instant now);

    @Modifying
    @Query("delete from LoginOtp o where o.expiresAt < :before")
    int deleteExpired(@Param("before") Instant before);
}
