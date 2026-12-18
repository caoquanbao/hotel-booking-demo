package com.hotelbooking.renter.catalog;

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

/** Keeps the hotel read model in sync with Booking's catalogue (idempotent through processed_events). */
@Component
public class CatalogEventsConsumer {

    public static final String QUEUE = "renter.catalog-events";
    public static final String HOTEL_UPSERTED = "catalog.hotel.upserted";
    public static final String RATING_UPDATED = "catalog.hotel.rating_updated";
    private static final String CONSUMER = "renter.hotels";

    record HotelUpserted(Long hotelId, String externalCode, Long ownerUserId, String name, String location) {
    }

    record RatingUpdated(Long hotelId, Double rating, Integer reviewCount) {
    }

    private final JsonMapper json;
    private final ProcessedEventGuard guard;
    private final Hotels hotels;

    public CatalogEventsConsumer(JsonMapper json, ProcessedEventGuard guard, Hotels hotels) {
        this.json = json;
        this.guard = guard;
        this.hotels = hotels;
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

    /** Package-visible so tests can drive the consumer without a broker. */
    @Transactional
    public void handle(EventEnvelope envelope) {
        if (!guard.firstDelivery(envelope.eventId(), CONSUMER)) {
            return;
        }
        switch (envelope.eventType()) {
            case HOTEL_UPSERTED -> {
                HotelUpserted e = EventMessages.payload(json, envelope, HotelUpserted.class);
                if (e.hotelId() == null || e.name() == null) {
                    throw new AmqpRejectAndDontRequeueException("hotelId/name missing");
                }
                hotels.upsert(e.hotelId(), e.externalCode(), e.ownerUserId(), e.name(), e.location());
            }
            case RATING_UPDATED -> {
                RatingUpdated e = EventMessages.payload(json, envelope, RatingUpdated.class);
                if (e.hotelId() == null || e.rating() == null || e.reviewCount() == null) {
                    throw new AmqpRejectAndDontRequeueException("rating fields missing");
                }
                hotels.updateRating(e.hotelId(), e.rating(), e.reviewCount());
            }
            default -> { // other catalogue events are not needed here
            }
        }
    }

    @Configuration(proxyBeanMethods = false)
    static class Topology {
        @Bean
        Declarables renterCatalogQueue() {
            return EventTopology.consumerQueue(QUEUE, HOTEL_UPSERTED, RATING_UPDATED);
        }
    }
}
