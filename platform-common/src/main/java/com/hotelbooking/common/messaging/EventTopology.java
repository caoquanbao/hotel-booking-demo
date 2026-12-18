package com.hotelbooking.common.messaging;

import org.springframework.amqp.core.Binding;
import org.springframework.amqp.core.BindingBuilder;
import org.springframework.amqp.core.Declarable;
import org.springframework.amqp.core.Declarables;
import org.springframework.amqp.core.DirectExchange;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.core.QueueBuilder;
import org.springframework.amqp.core.TopicExchange;

import java.util.ArrayList;
import java.util.List;

/**
 * RabbitMQ topology conventions.
 * <ul>
 *   <li>All integration events are published to the durable topic exchange {@value #EXCHANGE} with routing key = event type.</li>
 *   <li>Each consumer owns a durable queue bound to the routing keys it needs. Rejected messages (after the bounded
 *       listener retry) are dead-lettered to {@value #DLX} and land in {@code <queue>.dlq}.</li>
 * </ul>
 */
public final class EventTopology {

    public static final String EXCHANGE = "hotel.events";
    public static final String DLX = "hotel.events.dlx";

    private EventTopology() {
    }

    public static TopicExchange eventsExchange() {
        return new TopicExchange(EXCHANGE, true, false);
    }

    public static DirectExchange deadLetterExchange() {
        return new DirectExchange(DLX, true, false);
    }

    /** Declares {@code queue}, its DLQ and bindings for the given routing keys. */
    public static Declarables consumerQueue(String queue, String... routingKeys) {
        List<Declarable> declarables = new ArrayList<>();
        TopicExchange exchange = eventsExchange();
        DirectExchange dlx = deadLetterExchange();
        Queue main = QueueBuilder.durable(queue)
                .deadLetterExchange(DLX)
                .deadLetterRoutingKey(queue + ".dlq")
                .build();
        Queue dlq = QueueBuilder.durable(queue + ".dlq").build();
        declarables.add(exchange);
        declarables.add(dlx);
        declarables.add(main);
        declarables.add(dlq);
        declarables.add(BindingBuilder.bind(dlq).to(dlx).with(queue + ".dlq"));
        for (String key : routingKeys) {
            Binding binding = BindingBuilder.bind(main).to(exchange).with(key);
            declarables.add(binding);
        }
        return new Declarables(declarables);
    }
}
