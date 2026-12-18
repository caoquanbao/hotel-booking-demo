package com.hotelbooking.common.outbox;

import com.hotelbooking.common.events.EventEnvelope;
import com.hotelbooking.common.web.CorrelationId;
import org.slf4j.MDC;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.UUID;

/**
 * Transactional outbox writer. Must be called inside the business transaction (propagation MANDATORY) so the event
 * row commits or rolls back together with the state change it describes.
 */
public class OutboxWriter {

    private final JdbcTemplate jdbcTemplate;
    private final JsonMapper jsonMapper;
    private final String producer;

    public OutboxWriter(JdbcTemplate jdbcTemplate, JsonMapper jsonMapper, String producer) {
        this.jdbcTemplate = jdbcTemplate;
        this.jsonMapper = jsonMapper;
        this.producer = producer;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public String append(String aggregateType, String aggregateId, String eventType, int eventVersion, Object payload) {
        String eventId = UUID.randomUUID().toString();
        Instant now = Instant.now();
        EventEnvelope envelope = new EventEnvelope(
                eventId, eventType, eventVersion, now, producer,
                CorrelationId.currentOrNew(), MDC.get("traceId"),
                aggregateType, aggregateId, jsonMapper.valueToTree(payload));
        jdbcTemplate.update("""
                        INSERT INTO outbox_events
                          (id, aggregate_type, aggregate_id, event_type, event_version, payload, status, attempts,
                           next_attempt_at, created_at)
                        VALUES (?, ?, ?, ?, ?, ?, 'PENDING', 0, ?, ?)
                        """,
                eventId, aggregateType, aggregateId, eventType, eventVersion,
                jsonMapper.writeValueAsString(envelope), Timestamp.from(now), Timestamp.from(now));
        return eventId;
    }
}
