package com.hotelbooking.booking.review;

import com.hotelbooking.common.events.EventEnvelope;
import com.hotelbooking.common.events.EventMessages;
import com.hotelbooking.common.inbox.ProcessedEventGuard;
import com.hotelbooking.common.messaging.EventTopology;
import lombok.RequiredArgsConstructor;
import org.springframework.amqp.core.Declarables;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

import java.time.Instant;

/** Builds reviewer profiles from {@code auth.user.registered} (idempotent through processed_events). */
@Component
@RequiredArgsConstructor
public class AuthEventsConsumer {

    public static final String QUEUE = "booking.auth-events";
    private static final String CONSUMER = "booking.reviewer-profiles";

    record UserRegistered(Long userId, String email, String role, Instant registeredAt) {
    }

    private final JsonMapper json;
    private final ProcessedEventGuard guard;
    private final ReviewerProfiles profiles;

    @RabbitListener(queues = QUEUE)
    @Transactional
    public void onMessage(Message message) {
        try {
            EventEnvelope envelope = EventMessages.parse(json, message);
            if (!guard.firstDelivery(envelope.eventId(), CONSUMER)) {
                return;
            }
            UserRegistered event = EventMessages.payload(json, envelope, UserRegistered.class);
            if (event.userId() == null) {
                throw new org.springframework.amqp.AmqpRejectAndDontRequeueException("userId missing");
            }
            profiles.upsertRegistered(event.userId(), event.email(),
                    event.registeredAt() == null ? envelope.occurredAt() : event.registeredAt());
        } finally {
            EventMessages.clearContext();
        }
    }

    @Configuration(proxyBeanMethods = false)
    static class Topology {
        @Bean
        Declarables bookingAuthEventsQueue() {
            return EventTopology.consumerQueue(QUEUE, "auth.user.registered");
        }
    }
}
