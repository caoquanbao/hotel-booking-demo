package com.hotelbooking.booking.payment;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.Optional;

public interface PaymentRepository extends JpaRepository<Payment, Long> {

    Optional<Payment> findByOrderId(String orderId);

    Optional<Payment> findByBookingId(long bookingId);

    /** Scalar lookup that does not put a (soon stale) Payment into the persistence context before locking. */
    @Query("select p.bookingId from Payment p where p.orderId = :orderId")
    Optional<Long> findBookingIdByOrderId(@Param("orderId") String orderId);

    @Query(value = "SELECT * FROM payments WHERE order_id = :orderId FOR UPDATE", nativeQuery = true)
    Optional<Payment> lockByOrderId(@Param("orderId") String orderId);

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("""
            UPDATE Payment p SET p.status = 'SUCCEEDED', p.paidAt = :now, p.providerTxnId = :txn
            WHERE p.id = :id AND p.status = 'PENDING'""")
    int markSucceeded(@Param("id") long id, @Param("txn") String providerTxnId, @Param("now") Instant now);

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("UPDATE Payment p SET p.status = :to, p.failureReason = :reason WHERE p.id = :id AND p.status = :from")
    int transition(@Param("id") long id, @Param("from") PaymentStatus from, @Param("to") PaymentStatus to,
                   @Param("reason") String reason);

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("""
            UPDATE Payment p SET p.status = 'REFUND_PENDING', p.paidAt = COALESCE(p.paidAt, :now),
                   p.providerTxnId = COALESCE(p.providerTxnId, :txn), p.failureReason = :reason
            WHERE p.id = :id AND p.status <> 'REFUND_PENDING'""")
    int markRefundPending(@Param("id") long id, @Param("txn") String providerTxnId, @Param("reason") String reason,
                          @Param("now") Instant now);
}
