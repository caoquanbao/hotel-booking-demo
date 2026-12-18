package com.hotelbooking.common.inbox;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Timestamp;
import java.time.Instant;

/**
 * Consumer-side idempotency ("inbox"). Call {@link #firstDelivery} inside the consumer's transaction before applying
 * side effects: the marker row commits together with the effects, and if processing fails the marker rolls back so a
 * redelivery is processed again.
 */
public class ProcessedEventGuard {

    private final JdbcTemplate jdbcTemplate;

    public ProcessedEventGuard(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    /** @return true when this consumer has not processed the event yet (and records it), false for a duplicate. */
    @Transactional(propagation = Propagation.MANDATORY)
    public boolean firstDelivery(String eventId, String consumer) {
        int inserted = jdbcTemplate.update(
                "INSERT IGNORE INTO processed_events (event_id, consumer, processed_at) VALUES (?, ?, ?)",
                eventId, consumer, Timestamp.from(Instant.now()));
        return inserted == 1;
    }
}
