package com.hotelbooking.common.messaging;

import com.hotelbooking.common.inbox.ProcessedEventGuard;
import com.hotelbooking.common.outbox.OutboxProperties;
import com.hotelbooking.common.outbox.OutboxRelay;
import com.hotelbooking.common.outbox.OutboxWriter;
import com.hotelbooking.common.scheduling.DbLock;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.amqp.core.DirectExchange;
import org.springframework.amqp.core.TopicExchange;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(OutboxProperties.class)
public class PlatformMessagingConfiguration {

    @Bean
    public OutboxWriter outboxWriter(JdbcTemplate jdbcTemplate, JsonMapper jsonMapper,
                                     @Value("${spring.application.name}") String applicationName) {
        return new OutboxWriter(jdbcTemplate, jsonMapper, applicationName);
    }

    @Bean
    public OutboxRelay outboxRelay(JdbcTemplate jdbcTemplate, RabbitTemplate rabbitTemplate,
                                   TransactionTemplate transactionTemplate, OutboxProperties properties,
                                   MeterRegistry meterRegistry) {
        rabbitTemplate.setMandatory(true);
        return new OutboxRelay(jdbcTemplate, rabbitTemplate, transactionTemplate, properties, meterRegistry);
    }

    @Bean
    public com.hotelbooking.common.notification.NotificationRequests notificationRequests(OutboxWriter outboxWriter) {
        return new com.hotelbooking.common.notification.NotificationRequests(outboxWriter);
    }

    @Bean
    public ProcessedEventGuard processedEventGuard(JdbcTemplate jdbcTemplate) {
        return new ProcessedEventGuard(jdbcTemplate);
    }

    @Bean
    public DbLock dbLock(JdbcTemplate jdbcTemplate) {
        return new DbLock(jdbcTemplate);
    }

    @Bean
    public TopicExchange hotelEventsExchange() {
        return EventTopology.eventsExchange();
    }

    @Bean
    public DirectExchange hotelEventsDeadLetterExchange() {
        return EventTopology.deadLetterExchange();
    }
}
