package com.hotelbooking.common.events;

import tools.jackson.databind.JsonNode;

import java.time.Instant;

/**
 * Versioned envelope for every integration event (contract and event catalogue: docs/diagrams.md section 4).
 *
 * @param eventId       unique id; consumers de-duplicate on it (delivery is at-least-once)
 * @param eventType     routing key, e.g. {@code booking.confirmed}
 * @param eventVersion  schema version of {@code payload}; consumers must ignore unknown fields
 * @param occurredAt    when the business fact happened (producer clock)
 * @param producer      producing service name
 * @param correlationId request correlation id, for log/trace correlation across services
 * @param traceId       trace id active when the event was recorded (may be null)
 * @param aggregateType aggregate type, e.g. {@code Booking}
 * @param aggregateId   aggregate id; events of one aggregate are produced in commit order
 * @param payload       event specific body
 */
public record EventEnvelope(
        String eventId,
        String eventType,
        int eventVersion,
        Instant occurredAt,
        String producer,
        String correlationId,
        String traceId,
        String aggregateType,
        String aggregateId,
        JsonNode payload
) {
}
