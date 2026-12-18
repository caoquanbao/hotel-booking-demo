package com.hotelbooking.booking.booking;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.time.LocalDate;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface BookingRepository extends JpaRepository<Booking, Long> {

    Optional<Booking> findByUserIdAndIdempotencyKey(long userId, String idempotencyKey);

    List<Booking> findByUserIdOrderByCreatedAtDesc(long userId);

    boolean existsByUserIdAndHotelIdAndStatusIn(long userId, long hotelId, Collection<BookingStatus> statuses);

    @Query(value = "SELECT * FROM bookings WHERE id = :id FOR UPDATE", nativeQuery = true)
    Optional<Booking> lockById(@Param("id") long id);

    @Query(value = """
            SELECT id FROM bookings WHERE status = 'PENDING_PAYMENT' AND hold_expires_at < :now
            ORDER BY hold_expires_at LIMIT :limit""", nativeQuery = true)
    List<Long> findExpiredHolds(@Param("now") Instant now, @Param("limit") int limit);

    @Query(value = """
            SELECT id FROM bookings WHERE status = 'CONFIRMED' AND check_out <= :today
            ORDER BY check_out LIMIT :limit""", nativeQuery = true)
    List<Long> findFinishedStays(@Param("today") LocalDate today, @Param("limit") int limit);

    // ---- conditional state transitions: each returns 1 only for the caller that performed the transition ----

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("UPDATE Booking b SET b.status = 'CONFIRMED', b.confirmedAt = :now WHERE b.id = :id AND b.status = 'PENDING_PAYMENT'")
    int confirm(@Param("id") long id, @Param("now") Instant now);

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("UPDATE Booking b SET b.status = 'PAYMENT_FAILED', b.cancelledAt = :now WHERE b.id = :id AND b.status = 'PENDING_PAYMENT'")
    int markPaymentFailed(@Param("id") long id, @Param("now") Instant now);

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("""
            UPDATE Booking b SET b.status = 'EXPIRED', b.cancelledAt = :now
            WHERE b.id = :id AND b.status = 'PENDING_PAYMENT' AND b.holdExpiresAt < :now""")
    int expire(@Param("id") long id, @Param("now") Instant now);

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("""
            UPDATE Booking b SET b.status = 'CANCELLED', b.cancelledAt = :now
            WHERE b.id = :id AND b.userId = :userId AND b.status = :from""")
    int cancel(@Param("id") long id, @Param("userId") long userId, @Param("from") BookingStatus from, @Param("now") Instant now);

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("""
            UPDATE Booking b SET b.status = 'COMPLETED', b.completedAt = :now
            WHERE b.id = :id AND b.status = 'CONFIRMED' AND b.checkOut <= :today""")
    int complete(@Param("id") long id, @Param("today") LocalDate today, @Param("now") Instant now);
}
