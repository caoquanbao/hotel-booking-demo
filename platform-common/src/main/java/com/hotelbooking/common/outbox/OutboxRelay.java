package com.hotelbooking.common.outbox;

import com.hotelbooking.common.messaging.EventTopology;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.AmqpConnectException;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageDeliveryMode;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.rabbit.connection.CorrelationData;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Publishes pending outbox rows to RabbitMQ.
 * <ul>
 *   <li>Rows are claimed with {@code SELECT ... FOR UPDATE SKIP LOCKED}, so several instances can run the relay
 *       concurrently without publishing the same row twice in parallel.</li>
 *   <li>Each message is persistent and waits for a broker publisher confirm before the row is marked SENT.
 *       A crash between confirm and commit re-publishes the row: delivery is at-least-once, consumers de-duplicate.</li>
 *   <li>Failures back off exponentially up to {@code maxBackoff} and the row always stays PENDING: a broker outage
 *       is not a reason to give up on an event (an earlier version marked rows FAILED after 20 attempts, about an hour
 *       of outage, and nothing ever retried them). From {@code maxAttempts} on, every failure is logged at ERROR and
 *       counted in {@code outbox.publish.stuck}; the backlog alert covers it (runbooks/outbox-backlog.md).</li>
 *   <li>The claiming transaction runs at READ COMMITTED. At MySQL's default REPEATABLE READ the locking read also takes
 *       gap locks on the scanned index ranges, and every new outbox row (status PENDING, published_at NULL) falls into
 *       such a gap. While a publish was slow (broker down) the transaction stayed open and blocked every business
 *       transaction that writes an event, so bookings and payments timed out during a RabbitMQ outage (AUDIT ARC-20).
 *       READ COMMITTED takes record locks only: the claimed rows stay protected from other relays, inserts proceed.</li>
 *   <li>A batch stops at the first broker connection failure or confirm timeout instead of waiting for every row in
 *       turn, which keeps the claiming transaction short while the broker is unreachable.</li>
 * </ul>
 */
public class OutboxRelay {

    private static final Logger log = LoggerFactory.getLogger(OutboxRelay.class);

    private final JdbcTemplate jdbcTemplate;
    private final RabbitTemplate rabbitTemplate;
    private final TransactionTemplate transactionTemplate;
    private final OutboxProperties properties;
    private final Counter published;
    private final Counter failures;
    private final Counter stuck;
    private final AtomicLong backlog = new AtomicLong();

    public OutboxRelay(JdbcTemplate jdbcTemplate, RabbitTemplate rabbitTemplate, TransactionTemplate transactionTemplate,
                       OutboxProperties properties, MeterRegistry meterRegistry) {
        this.jdbcTemplate = jdbcTemplate;
        this.rabbitTemplate = rabbitTemplate;
        this.transactionTemplate = readCommitted(transactionTemplate);
        this.properties = properties;
        this.published = Counter.builder("outbox.published").description("Outbox events confirmed by the broker").register(meterRegistry);
        this.failures = Counter.builder("outbox.publish.failures").description("Failed outbox publish attempts").register(meterRegistry);
        this.stuck = Counter.builder("outbox.publish.stuck").description("Publish failures of events past maxAttempts").register(meterRegistry);
        Gauge.builder("outbox.backlog", backlog, AtomicLong::get).description("Pending outbox events").register(meterRegistry);
    }

    private static TransactionTemplate readCommitted(TransactionTemplate template) {
        TransactionTemplate copy = new TransactionTemplate(template.getTransactionManager(), template);
        copy.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        return copy;
    }

    /** Isolation used for the claiming transaction (exposed for tests). */
    int isolationLevel() {
        return transactionTemplate.getIsolationLevel();
    }

    @Scheduled(fixedDelayString = "${platform.outbox.relay-interval-ms:500}")
    public void relay() {
        if (!properties.isEnabled()) {
            return;
        }
        try {
            int processed;
            do {
                Integer count = transactionTemplate.execute(status -> publishBatch());
                processed = count == null ? 0 : count;
            } while (processed == properties.getBatchSize());
            Long pending = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM outbox_events WHERE status = 'PENDING'", Long.class);
            backlog.set(pending == null ? 0 : pending);
        } catch (RuntimeException ex) {
            log.warn("Outbox relay iteration failed: {}", ex.getMessage());
        }
    }

    int publishBatch() {
        List<Row> rows = jdbcTemplate.query("""
                        SELECT id, event_type, payload, attempts FROM outbox_events
                        WHERE status = 'PENDING' AND next_attempt_at <= ?
                        ORDER BY created_at, id
                        LIMIT ?
                        FOR UPDATE SKIP LOCKED
                        """,
                (rs, i) -> new Row(rs.getString("id"), rs.getString("event_type"), rs.getString("payload"), rs.getInt("attempts")),
                Timestamp.from(Instant.now()), properties.getBatchSize());
        for (Row row : rows) {
            try {
                publish(row);
                if (properties.getRedactAfterSend().contains(row.eventType())) {
                    jdbcTemplate.update("""
                                    UPDATE outbox_events SET status = 'SENT', published_at = ?, last_error = NULL,
                                      payload = JSON_OBJECT('redacted', TRUE) WHERE id = ?""",
                            Timestamp.from(Instant.now()), row.id());
                } else {
                    jdbcTemplate.update("UPDATE outbox_events SET status = 'SENT', published_at = ?, last_error = NULL WHERE id = ?",
                            Timestamp.from(Instant.now()), row.id());
                }
                published.increment();
            } catch (Exception ex) {
                failures.increment();
                int attempts = row.attempts() + 1;
                long backoffSeconds = Math.min(properties.getMaxBackoff().toSeconds(), (long) Math.pow(2, Math.min(attempts, 16)));
                String error = ex.getMessage() == null ? ex.getClass().getSimpleName() : ex.getMessage();
                jdbcTemplate.update("UPDATE outbox_events SET attempts = ?, status = 'PENDING', next_attempt_at = ?, last_error = ? WHERE id = ?",
                        attempts, Timestamp.from(Instant.now().plusSeconds(backoffSeconds)),
                        error.length() > 500 ? error.substring(0, 500) : error, row.id());
                if (attempts >= properties.getMaxAttempts()) {
                    stuck.increment();
                    log.error("Outbox event id={} type={} still unpublished after {} attempts, next try in {}s: {}",
                            row.id(), row.eventType(), attempts, backoffSeconds, error);
                } else {
                    log.warn("Outbox publish failed id={} type={} attempt={}: {}", row.id(), row.eventType(), attempts, error);
                }
                if (brokerUnavailable(ex)) {
                    // the remaining claimed rows are released untouched when this transaction commits
                    return rows.size() == properties.getBatchSize() ? rows.size() - 1 : rows.size();
                }
            }
        }
        return rows.size();
    }

    private static boolean brokerUnavailable(Exception ex) {
        return ex instanceof AmqpConnectException || ex instanceof TimeoutException;
    }

    private void publish(Row row) throws Exception {
        MessageProperties props = new MessageProperties();
        props.setContentType(MessageProperties.CONTENT_TYPE_JSON);
        props.setContentEncoding(StandardCharsets.UTF_8.name());
        props.setDeliveryMode(MessageDeliveryMode.PERSISTENT);
        props.setMessageId(row.id());
        props.setType(row.eventType());
        Message message = new Message(row.payload().getBytes(StandardCharsets.UTF_8), props);
        CorrelationData correlation = new CorrelationData(row.id());
        rabbitTemplate.send(EventTopology.EXCHANGE, row.eventType(), message, correlation);
        CorrelationData.Confirm confirm = correlation.getFuture().get(properties.getConfirmTimeout().toMillis(), TimeUnit.MILLISECONDS);
        if (!confirm.ack()) {
            throw new IllegalStateException("Broker nacked message: " + confirm.reason());
        }
        if (correlation.getReturned() != null) {
            // Routed nowhere: no consumer queue bound yet. The broker accepted it; keep it as sent but make it visible.
            log.warn("Outbox event {} ({}) was not routed to any queue", row.id(), row.eventType());
        }
    }

    @Scheduled(cron = "${platform.outbox.cleanup-cron:0 17 3 * * *}")
    public void cleanup() {
        Duration retention = properties.getRetention();
        int deleted = jdbcTemplate.update("DELETE FROM outbox_events WHERE status = 'SENT' AND published_at < ? LIMIT 10000",
                Timestamp.from(Instant.now().minus(retention)));
        if (deleted > 0) {
            log.info("Outbox cleanup removed {} sent events older than {}", deleted, retention);
        }
    }

    private record Row(String id, String eventType, String payload, int attempts) {
    }
}
