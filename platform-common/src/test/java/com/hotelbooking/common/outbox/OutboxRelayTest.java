package com.hotelbooking.common.outbox;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.AmqpConnectException;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.rabbit.connection.CorrelationData;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.transaction.support.TransactionTemplate;

import java.net.ConnectException;
import java.sql.ResultSet;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.startsWith;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Regression test (AUDIT ARC-17): a long broker outage must never turn an event into a dead row nobody retries. */
class OutboxRelayTest {

    @Test
    @SuppressWarnings("unchecked")
    void eventsPastMaxAttemptsStayPendingAndAreCountedAsStuck() throws Exception {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        RabbitTemplate rabbit = mock(RabbitTemplate.class);
        SimpleMeterRegistry meters = new SimpleMeterRegistry();
        OutboxProperties props = new OutboxProperties();
        ResultSet rs = mock(ResultSet.class);
        when(rs.getString("id")).thenReturn("evt-1");
        when(rs.getString("event_type")).thenReturn("booking.confirmed");
        when(rs.getString("payload")).thenReturn("{}");
        when(rs.getInt("attempts")).thenReturn(props.getMaxAttempts() + 5);
        when(jdbc.query(anyString(), any(RowMapper.class), any(), any())).thenAnswer(inv ->
                java.util.List.of(((RowMapper<Object>) inv.getArgument(1)).mapRow(rs, 0)));
        doThrow(new AmqpConnectException(new ConnectException("broker down")))
                .when(rabbit).send(anyString(), anyString(), any(Message.class), any(CorrelationData.class));

        OutboxRelay relay = new OutboxRelay(jdbc, rabbit, mock(TransactionTemplate.class), props, meters);
        assertThat(relay.publishBatch()).isEqualTo(1);

        verify(jdbc).update(startsWith("UPDATE outbox_events SET attempts = ?, status = 'PENDING'"),
                eq(props.getMaxAttempts() + 6), any(), any(), eq("evt-1"));
        verify(jdbc, never()).update(org.mockito.ArgumentMatchers.contains("FAILED"), any(Object[].class));
        assertThat(meters.counter("outbox.publish.stuck").count()).isEqualTo(1.0);
        assertThat(meters.counter("outbox.publish.failures").count()).isEqualTo(1.0);
    }
}
