package com.hotelbooking.booking.refund;

import com.hotelbooking.booking.booking.Booking;
import com.hotelbooking.booking.booking.BookingEvents;
import com.hotelbooking.booking.payment.Payment;
import com.hotelbooking.booking.payment.PaymentRepository;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;

/**
 * Applies a refund decision inside the caller's transaction: moves the payment to REFUND_PENDING (conditional, so a
 * second attempt is a no-op), writes the audit row and the {@code payment.refund_required} event plus ops alert. The
 * actual money movement is done by an operator / provider integration that consumes those (ADR-0011).
 */
@Service
public class RefundService {

    private final RefundPolicy policy;
    private final RefundLedger ledger;
    private final PaymentRepository payments;
    private final BookingEvents events;
    private final MeterRegistry meters;

    public RefundService(RefundPolicy policy, RefundLedger ledger, PaymentRepository payments, BookingEvents events, MeterRegistry meters) {
        this.policy = policy;
        this.ledger = ledger;
        this.payments = payments;
        this.events = events;
        this.meters = meters;
    }

    /** Customer cancelled a paid booking. Caller has already won the CONFIRMED -> CANCELLED transition. */
    @Transactional(propagation = Propagation.MANDATORY)
    public RefundPolicy.Decision onCancellation(Payment payment, Booking booking, Instant now) {
        RefundPolicy.Decision d = policy.forCancellation(payment.getAmount(), booking.getCheckIn(), now);
        String detail = "booking cancelled by customer";
        if (d.refundable()) {
            if (payments.markRefundPending(payment.getId(), null, detail + " (" + d.rule() + ")", now) != 1) {
                throw new IllegalStateException("payment " + payment.getId() + " already has a refund");
            }
            events.refundRequired(payment, d, detail);
        }
        ledger.record(payment, d, detail);
        count(d);
        return d;
    }

    /**
     * Money arrived for an order that can no longer be honoured. Returns false when a refund for this payment was
     * already recorded (duplicate or racing callback).
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public boolean onUnfulfilled(Payment payment, RefundPolicy.Reason reason, String providerTxnId, String detail, Instant now) {
        if (payments.markRefundPending(payment.getId(), providerTxnId, detail, now) != 1) {
            return false;
        }
        RefundPolicy.Decision d = policy.forUnfulfilled(payment.getAmount(), reason);
        ledger.record(payment, d, detail);
        if (d.refundable()) {
            events.refundRequired(payment, d, detail);
        }
        count(d);
        return true;
    }

    private void count(RefundPolicy.Decision d) {
        meters.counter("booking.refunds", "reason", d.reason().name(), "refundable", String.valueOf(d.refundable())).increment();
    }
}
