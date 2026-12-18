package com.hotelbooking.common.notification;

import com.hotelbooking.common.outbox.OutboxWriter;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Writes a {@code notification.requested} event to the outbox (same transaction as the business change). The
 * Notification service consumes it; payloads may contain one-time secrets (OTP, links), so the relay redacts them
 * after publishing (see {@code platform.outbox.redact-after-send}).
 */
public class NotificationRequests {

    public static final String EVENT_TYPE = "notification.requested";

    private final OutboxWriter outboxWriter;

    public NotificationRequests(OutboxWriter outboxWriter) {
        this.outboxWriter = outboxWriter;
    }

    /**
     * @param aggregateType  aggregate the notification is about (User, Booking, ...)
     * @param aggregateId    its id
     * @param idempotencyKey stable key: the Notification service sends each key at most once
     */
    public void email(String type, String aggregateType, String aggregateId, String email, Map<String, Object> payload,
                      String idempotencyKey) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("type", type);
        body.put("recipient", Map.of("email", email, "name", email));
        body.put("payload", payload);
        body.put("metadata", Map.of("idempotencyKey", idempotencyKey));
        outboxWriter.append(aggregateType, aggregateId, EVENT_TYPE, 1, body);
    }

    /** Operations alert (the Notification service routes these types to the ops Telegram chat; no recipient). */
    public void opsAlert(String type, String aggregateType, String aggregateId, Map<String, Object> payload, String idempotencyKey) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("type", type);
        body.put("recipient", Map.of());
        body.put("payload", payload);
        body.put("metadata", Map.of("idempotencyKey", idempotencyKey));
        outboxWriter.append(aggregateType, aggregateId, EVENT_TYPE, 1, body);
    }
}
