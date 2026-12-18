package com.hotelbooking.auth.service;

import com.hotelbooking.common.outbox.OutboxWriter;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Publishes {@code notification.requested} events through the outbox (same transaction as the state change).
 * The payload follows the Notification service contract: type, recipient, payload, metadata.idempotencyKey.
 */
@Component
@RequiredArgsConstructor
public class NotificationRequests {

    public static final String EVENT_TYPE = "notification.requested";

    private final OutboxWriter outboxWriter;

    public void email(String type, long userId, String email, Map<String, Object> payload, String idempotencyKey) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("type", type);
        body.put("recipient", Map.of("email", email, "name", email));
        body.put("payload", payload);
        body.put("metadata", Map.of("idempotencyKey", idempotencyKey));
        outboxWriter.append("User", String.valueOf(userId), EVENT_TYPE, 1, body);
    }
}
