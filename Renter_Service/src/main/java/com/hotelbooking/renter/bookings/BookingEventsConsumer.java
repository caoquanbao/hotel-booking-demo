package com.hotelbooking.renter.bookings;

import com.hotelbooking.common.events.EventEnvelope;
import com.hotelbooking.common.events.EventMessages;
import com.hotelbooking.common.inbox.ProcessedEventGuard;
import com.hotelbooking.common.messaging.EventTopology;
import org.springframework.amqp.AmqpRejectAndDontRequeueException;
import org.springframework.amqp.core.Declarables;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;

/**
 * Consumes booking lifecycle events: keeps the payout read model and creates the owner's in-app notification when a
 * booking is paid (replaces the old synchronous Booking → Renter HTTP call, so Renter being down never affects payment).
 */
@Component
public class BookingEventsConsumer {

    public static final String QUEUE = "renter.booking-events";
    public static final String CONFIRMED = "booking.confirmed";
    public static final String CANCELLED = "booking.cancelled";
    public static final String COMPLETED = "booking.completed";
    private static final String CONSUMER = "renter.bookings";

    record BookingEvent(Long bookingId, Long userId, Long hotelId, LocalDate checkIn, LocalDate checkOut, String currency,
                        BigDecimal finalPrice, BigDecimal commissionAmount, BigDecimal hotelPayout, String status,
                        String previousStatus, Instant completedAt) {
    }

    private final JsonMapper json;
    private final ProcessedEventGuard guard;
    private final BookingRecords records;
    private final OwnerNotifications ownerNotifications;

    public BookingEventsConsumer(JsonMapper json, ProcessedEventGuard guard, BookingRecords records,
                                 OwnerNotifications ownerNotifications) {
        this.json = json;
        this.guard = guard;
        this.records = records;
        this.ownerNotifications = ownerNotifications;
    }

    @RabbitListener(queues = QUEUE)
    @Transactional
    public void onMessage(Message message) {
        try {
            handle(EventMessages.parse(json, message));
        } finally {
            EventMessages.clearContext();
        }
    }

    @Transactional
    public void handle(EventEnvelope envelope) {
        if (!guard.firstDelivery(envelope.eventId(), CONSUMER)) {
            return;
        }
        BookingEvent e = EventMessages.payload(json, envelope, BookingEvent.class);
        if (e.bookingId() == null || e.hotelId() == null || e.userId() == null || e.checkIn() == null || e.checkOut() == null
                || e.finalPrice() == null || e.commissionAmount() == null || e.hotelPayout() == null) {
            throw new AmqpRejectAndDontRequeueException("booking event is missing required fields");
        }
        switch (envelope.eventType()) {
            case CONFIRMED -> {
                records.upsert(record(e, "CONFIRMED", null));
                ownerNotifications.bookingPaid(e.hotelId(), e.bookingId());
            }
            case CANCELLED -> {
                // only cancellations of paid bookings are relevant for partners
                if ("CONFIRMED".equals(e.previousStatus())) {
                    String status = "REFUND_PENDING".equals(e.status()) ? "REFUND_PENDING" : "CANCELLED";
                    records.upsert(record(e, status, null));
                }
            }
            case COMPLETED -> records.upsert(record(e, "COMPLETED",
                    e.completedAt() == null ? envelope.occurredAt() : e.completedAt()));
            default -> {
            }
        }
    }

    private static BookingRecords.Record record(BookingEvent e, String status, Instant completedAt) {
        return new BookingRecords.Record(e.bookingId(), e.hotelId(), e.userId(), e.checkIn(), e.checkOut(),
                e.currency() == null ? "VND" : e.currency(), e.finalPrice(), e.commissionAmount(), e.hotelPayout(),
                status, completedAt);
    }

    @Configuration(proxyBeanMethods = false)
    static class Topology {
        @Bean
        Declarables renterBookingQueue() {
            return EventTopology.consumerQueue(QUEUE, CONFIRMED, CANCELLED, COMPLETED);
        }
    }
}
