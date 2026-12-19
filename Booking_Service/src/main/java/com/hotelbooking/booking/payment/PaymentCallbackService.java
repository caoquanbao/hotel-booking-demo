package com.hotelbooking.booking.payment;

import com.hotelbooking.booking.booking.Booking;
import com.hotelbooking.booking.booking.BookingEvents;
import com.hotelbooking.booking.booking.BookingRepository;
import com.hotelbooking.booking.booking.BookingStatus;
import com.hotelbooking.booking.inventory.InventoryService;
import com.hotelbooking.booking.refund.RefundPolicy;
import com.hotelbooking.booking.refund.RefundService;
import com.hotelbooking.booking.review.ReviewerProfiles;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

import java.time.Instant;
import java.util.Map;
import java.util.Optional;

/**
 * Applies provider notifications (IPN). Order of checks: signature → known order → amount equals the booking amount →
 * payment state machine under row locks (booking row first, then payment row, the same order as cancel/expiry, so
 * they cannot deadlock). Every callback is recorded in payment_callbacks in its own transaction, whatever the outcome.
 */
@Slf4j
@Service
public class PaymentCallbackService {

    public enum Outcome {
        CONFIRMED, FAILED, DUPLICATE, LATE_PAYMENT_REFUND, INVALID_SIGNATURE, ORDER_NOT_FOUND, AMOUNT_MISMATCH, ERROR
    }

    private final PaymentGateways gateways;
    private final PaymentRepository payments;
    private final BookingRepository bookings;
    private final InventoryService inventory;
    private final BookingEvents events;
    private final ReviewerProfiles reviewerProfiles;
    private final TransactionTemplate tx;
    private final TransactionTemplate auditTx;
    private final JdbcTemplate jdbc;
    private final JsonMapper json;
    private final MeterRegistry meterRegistry;
    private final RefundService refunds;

    public PaymentCallbackService(PaymentGateways gateways, PaymentRepository payments, BookingRepository bookings,
                                  InventoryService inventory, BookingEvents events, ReviewerProfiles reviewerProfiles,
                                  PlatformTransactionManager txManager, JdbcTemplate jdbc, JsonMapper json, MeterRegistry meterRegistry,
                                  RefundService refunds) {
        this.gateways = gateways;
        this.payments = payments;
        this.bookings = bookings;
        this.inventory = inventory;
        this.events = events;
        this.reviewerProfiles = reviewerProfiles;
        this.tx = new TransactionTemplate(txManager);
        this.auditTx = new TransactionTemplate(txManager);
        this.auditTx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.jdbc = jdbc;
        this.json = json;
        this.meterRegistry = meterRegistry;
        this.refunds = refunds;
    }

    public Outcome handle(PaymentProvider provider, Map<String, String> params) {
        PaymentGateway.Callback cb = gateways.get(provider).parse(params);
        Outcome outcome;
        if (!cb.signatureValid()) {
            outcome = Outcome.INVALID_SIGNATURE;
        } else {
            try {
                outcome = tx.execute(status -> apply(cb));
            } catch (RuntimeException ex) {
                log.error("Payment callback processing failed for order {}", cb.orderId(), ex);
                record(cb, Outcome.ERROR);
                throw ex;
            }
        }
        record(cb, outcome);
        meterRegistry.counter("payment.callbacks", "provider", provider.name(), "outcome", outcome.name()).increment();
        log.info("Payment callback provider={} order={} outcome={}", provider, cb.orderId(), outcome);
        return outcome;
    }

    private Outcome apply(PaymentGateway.Callback cb) {
        // Read only the booking id first: loading the Payment entity before taking the locks would leave a stale
        // instance in the persistence context that the locking query then returns unchanged.
        Optional<Long> bookingId = cb.orderId() == null ? Optional.empty() : payments.findBookingIdByOrderId(cb.orderId());
        if (bookingId.isEmpty()) {
            return Outcome.ORDER_NOT_FOUND;
        }
        Booking booking = bookings.lockById(bookingId.get()).orElseThrow();
        Payment payment = payments.lockByOrderId(cb.orderId()).orElseThrow();
        if (cb.amount() == null || cb.amount().compareTo(payment.getAmount()) != 0
                || payment.getAmount().compareTo(booking.getFinalPrice()) != 0) {
            log.warn("Amount mismatch for order {}: callback={} expected={}", cb.orderId(), cb.amount(), payment.getAmount());
            return Outcome.AMOUNT_MISMATCH;
        }
        Instant now = Instant.now();
        return switch (payment.getStatus()) {
            case SUCCEEDED, REFUND_PENDING -> Outcome.DUPLICATE;
            case FAILED, CANCELLED, EXPIRED -> {
                if (!cb.success()) {
                    yield Outcome.DUPLICATE;
                }
                // Money arrived for an order we no longer honour: record it and require a refund; never revive the booking.
                RefundPolicy.Reason reason = payment.getStatus() == PaymentStatus.EXPIRED
                        ? RefundPolicy.Reason.PAID_AFTER_EXPIRY : RefundPolicy.Reason.BOOKING_UNAVAILABLE;
                refunds.onUnfulfilled(payment, reason, cb.providerTxnId(), "payment succeeded after the order was " + payment.getStatus(), now);
                yield Outcome.LATE_PAYMENT_REFUND;
            }
            case PENDING -> cb.success() ? onSuccess(booking, payment, cb, now) : onFailure(booking, payment, cb, now);
        };
    }

    private Outcome onSuccess(Booking booking, Payment payment, PaymentGateway.Callback cb, Instant now) {
        payments.markSucceeded(payment.getId(), cb.providerTxnId(), now);
        if (bookings.confirm(booking.getId(), now) == 1) {
            booking.setStatus(BookingStatus.CONFIRMED);
            booking.setConfirmedAt(now);
            reviewerProfiles.increment(booking.getUserId(), ReviewerProfiles.Counter.TOTAL_BOOKINGS);
            events.confirmed(booking, payment);
            return Outcome.CONFIRMED;
        }
        // The booking left PENDING_PAYMENT (expired or cancelled) before the money arrived.
        RefundPolicy.Reason reason = booking.getStatus() == BookingStatus.EXPIRED
                ? RefundPolicy.Reason.PAID_AFTER_EXPIRY : RefundPolicy.Reason.BOOKING_UNAVAILABLE;
        refunds.onUnfulfilled(payment, reason, cb.providerTxnId(), "booking was " + booking.getStatus() + " when payment arrived", now);
        return Outcome.LATE_PAYMENT_REFUND;
    }

    private Outcome onFailure(Booking booking, Payment payment, PaymentGateway.Callback cb, Instant now) {
        String reason = "provider result " + cb.resultCode();
        payments.transition(payment.getId(), PaymentStatus.PENDING, PaymentStatus.FAILED, reason);
        if (bookings.markPaymentFailed(booking.getId(), now) == 1) {
            inventory.releaseAllNights(booking.getRoomTypeId(), booking.getCheckIn(), booking.getCheckOut(), booking.getRooms());
            booking.setStatus(BookingStatus.PAYMENT_FAILED);
            events.paymentFailed(booking, payment, reason);
        }
        return Outcome.FAILED;
    }

    private void record(PaymentGateway.Callback cb, Outcome outcome) {
        try {
            auditTx.executeWithoutResult(status -> jdbc.update(
                    "INSERT INTO payment_callbacks (provider, order_id, signature_valid, outcome, payload) VALUES (?, ?, ?, ?, ?)",
                    cb.provider().name(), truncate(cb.orderId()), cb.signatureValid(), outcome.name(),
                    json.writeValueAsString(cb.sanitizedPayload())));
        } catch (RuntimeException ex) {
            log.warn("Could not record payment callback for order {}", cb.orderId(), ex);
        }
    }

    private static String truncate(String value) {
        return value == null || value.length() <= 64 ? value : value.substring(0, 64);
    }
}
