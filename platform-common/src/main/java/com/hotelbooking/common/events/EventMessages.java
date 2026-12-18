package com.hotelbooking.common.events;

import com.hotelbooking.common.web.CorrelationId;
import org.slf4j.MDC;
import org.springframework.amqp.AmqpRejectAndDontRequeueException;
import org.springframework.amqp.core.Message;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

import java.nio.charset.StandardCharsets;

/** Helpers for consumers: parse an {@link EventEnvelope} and restore the correlation id into the MDC. */
public final class EventMessages {

    private EventMessages() {
    }

    /**
     * Parses the message body. A body that is not a valid envelope is a poison message: it is rejected without
     * requeue (straight to the DLQ) instead of being retried.
     */
    public static EventEnvelope parse(JsonMapper jsonMapper, Message message) {
        try {
            EventEnvelope envelope = jsonMapper.readValue(new String(message.getBody(), StandardCharsets.UTF_8), EventEnvelope.class);
            if (envelope.eventId() == null || envelope.eventType() == null || envelope.payload() == null) {
                throw new AmqpRejectAndDontRequeueException("Event envelope is missing required fields");
            }
            if (envelope.correlationId() != null) {
                MDC.put(CorrelationId.MDC_KEY, CorrelationId.sanitizeOrGenerate(envelope.correlationId()));
            }
            return envelope;
        } catch (JacksonException ex) {
            throw new AmqpRejectAndDontRequeueException("Malformed event envelope", ex);
        }
    }

    public static <T> T payload(JsonMapper jsonMapper, EventEnvelope envelope, Class<T> type) {
        try {
            return jsonMapper.treeToValue(envelope.payload(), type);
        } catch (JacksonException ex) {
            throw new AmqpRejectAndDontRequeueException("Payload of " + envelope.eventType() + " v" + envelope.eventVersion() + " is invalid", ex);
        }
    }

    public static void clearContext() {
        MDC.remove(CorrelationId.MDC_KEY);
    }
}
