package com.hotelbooking.common.outbox;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.rabbit.connection.CorrelationData;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.mysql.MySQLContainer;
import org.testcontainers.utility.DockerImageName;

import java.sql.Connection;
import java.sql.Statement;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;

/**
 * Regression test for AUDIT ARC-20, found by the CI failure-injection run: while a publish hung (RabbitMQ stopped),
 * the relay's claiming transaction held gap locks at REPEATABLE READ and every business transaction that inserts an
 * outbox row (booking, payment) waited until it timed out. Uses a real MySQL 8.4 because the bug is InnoDB locking.
 */
@Testcontainers
class OutboxRelayLockingTest {

    static final MySQLContainer MYSQL = new MySQLContainer(DockerImageName.parse("mysql:8.4")).withDatabaseName("relay_db");

    static DriverManagerDataSource dataSource;
    static JdbcTemplate jdbc;

    @BeforeAll
    static void start() {
        MYSQL.start();
        dataSource = new DriverManagerDataSource(MYSQL.getJdbcUrl(), MYSQL.getUsername(), MYSQL.getPassword());
        jdbc = new JdbcTemplate(dataSource);
        // same definition as the services' V1 migrations
        jdbc.execute("""
                CREATE TABLE outbox_events (
                    id              CHAR(36)     NOT NULL PRIMARY KEY,
                    aggregate_type  VARCHAR(64)  NOT NULL,
                    aggregate_id    VARCHAR(64)  NOT NULL,
                    event_type      VARCHAR(128) NOT NULL,
                    event_version   INT          NOT NULL,
                    payload         JSON         NOT NULL,
                    status          VARCHAR(16)  NOT NULL,
                    attempts        INT          NOT NULL DEFAULT 0,
                    next_attempt_at TIMESTAMP(3) NOT NULL,
                    last_error      VARCHAR(500) NULL,
                    created_at      TIMESTAMP(3) NOT NULL,
                    published_at    TIMESTAMP(3) NULL,
                    INDEX idx_outbox_pending (status, next_attempt_at, created_at),
                    INDEX idx_outbox_published (status, published_at)
                )""");
    }

    @AfterAll
    static void stop() {
        MYSQL.stop();
    }

    @BeforeEach
    void clean() {
        jdbc.update("DELETE FROM outbox_events");
        // a published event and a pending one, like a running system
        insertEvent(jdbc, "SENT");
        insertEvent(jdbc, "PENDING");
    }

    @Test
    void aHangingPublishDoesNotBlockNewOutboxRows() throws Exception {
        CountDownLatch publishing = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        RabbitTemplate rabbit = mock(RabbitTemplate.class);
        doAnswer(inv -> {                         // the broker is unreachable: send() hangs while the row is claimed
            publishing.countDown();
            release.await(30, TimeUnit.SECONDS);
            throw new org.springframework.amqp.AmqpConnectException(new java.net.ConnectException("broker down"));
        }).when(rabbit).send(anyString(), anyString(), any(Message.class), any(CorrelationData.class));

        // the services pass a TransactionTemplate with default (REPEATABLE READ in MySQL) isolation
        TransactionTemplate serviceDefault = new TransactionTemplate(new DataSourceTransactionManager(dataSource));
        OutboxRelay relay = new OutboxRelay(jdbc, rabbit, serviceDefault, new OutboxProperties(), new SimpleMeterRegistry());
        assertThat(relay.isolationLevel()).isEqualTo(TransactionDefinition.ISOLATION_READ_COMMITTED);

        CompletableFuture<Void> relayRun = CompletableFuture.runAsync(relay::relay);
        try {
            assertThat(publishing.await(10, TimeUnit.SECONDS)).as("relay claimed the pending row").isTrue();

            // a business transaction writing its event while the relay transaction is still open
            long started = System.nanoTime();
            try (Connection c = dataSource.getConnection(); Statement st = c.createStatement()) {
                st.execute("SET SESSION innodb_lock_wait_timeout = 3");
                c.setAutoCommit(false);
                st.executeUpdate(insertSql("PENDING"));
                c.commit();
            }
            long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);
            assertThat(elapsedMs).as("insert must not wait for the relay").isLessThan(2_000);
        } finally {
            release.countDown();
            relayRun.get(30, TimeUnit.SECONDS);
        }

        // the claimed row was retried later, not lost; the new row is pending for the next run
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM outbox_events WHERE status = 'PENDING'", Integer.class)).isEqualTo(2);
        assertThat(jdbc.queryForObject("SELECT MAX(attempts) FROM outbox_events WHERE status = 'PENDING'", Integer.class)).isEqualTo(1);
    }

    @Test
    void aBatchStopsAtTheFirstBrokerFailure() {
        for (int i = 0; i < 4; i++) {
            insertEvent(jdbc, "PENDING");
        }
        RabbitTemplate rabbit = mock(RabbitTemplate.class);
        java.util.concurrent.atomic.AtomicInteger sends = new java.util.concurrent.atomic.AtomicInteger();
        doAnswer(inv -> {
            sends.incrementAndGet();
            throw new org.springframework.amqp.AmqpConnectException(new java.net.ConnectException("broker down"));
        }).when(rabbit).send(anyString(), anyString(), any(Message.class), any(CorrelationData.class));
        OutboxRelay relay = new OutboxRelay(jdbc, rabbit,
                new TransactionTemplate(new DataSourceTransactionManager(dataSource)), new OutboxProperties(), new SimpleMeterRegistry());

        relay.relay();

        assertThat(sends.get()).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM outbox_events WHERE status = 'PENDING' AND attempts = 0", Integer.class))
                .as("untried rows stay pending, untouched").isEqualTo(4);
    }

    private static void insertEvent(JdbcTemplate jdbc, String status) {
        jdbc.update(insertSql(status));
    }

    private static String insertSql(String status) {
        String published = "SENT".equals(status) ? "NOW(3)" : "NULL";
        return "INSERT INTO outbox_events (id, aggregate_type, aggregate_id, event_type, event_version, payload, status,"
                + " attempts, next_attempt_at, created_at, published_at) VALUES ('" + UUID.randomUUID() + "', 'Booking', '1',"
                + " 'booking.confirmed', 1, JSON_OBJECT('a', 1), '" + status + "', 0, NOW(3) - INTERVAL 1 SECOND, NOW(3), "
                + published + ")";
    }
}
