package com.hotelbooking.gateway;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.cloud.gateway.filter.ratelimit.KeyResolver;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.WebFilter;
import org.springframework.web.server.WebFilterChain;
import reactor.core.publisher.Mono;

import java.net.InetSocketAddress;
import java.util.UUID;
import java.util.regex.Pattern;

@Configuration(proxyBeanMethods = false)
public class EdgeFilters {

    public static final String CORRELATION_HEADER = "X-Correlation-Id";
    /** Exchange attribute with the path the client asked for (the fallback controller sees its own forward path). */
    public static final String CLIENT_PATH_ATTR = "gateway.clientPath";
    private static final Pattern SAFE_ID = Pattern.compile("[A-Za-z0-9._-]{1,64}");
    private static final Logger access = LoggerFactory.getLogger("gateway.access");

    /**
     * Runs before security and routing: drops client-supplied forwarding headers (the gateway is the edge, so only
     * its own view of the client address may reach the services' rate limits and audit logs) and assigns a
     * correlation id that the services, events and logs carry on.
     */
    @Bean
    WebFilter edgeRequestFilter() {
        return new OrderedEdgeFilter();
    }

    static final class OrderedEdgeFilter implements WebFilter, Ordered {
        @Override
        public Mono<Void> filter(ServerWebExchange exchange, WebFilterChain chain) {
            long start = System.nanoTime();
            String incoming = exchange.getRequest().getHeaders().getFirst(CORRELATION_HEADER);
            String correlationId = incoming != null && SAFE_ID.matcher(incoming).matches() ? incoming : UUID.randomUUID().toString();
            ServerHttpRequest request = exchange.getRequest().mutate().headers(h -> {
                h.remove("Forwarded");
                h.remove("X-Forwarded-For");
                h.remove("X-Forwarded-Host");
                h.remove("X-Forwarded-Proto");
                h.remove("X-Forwarded-Port");
                h.remove("X-Forwarded-Prefix");
                h.remove("X-Real-IP");
                h.set(CORRELATION_HEADER, correlationId);
            }).build();
            exchange.getResponse().getHeaders().set(CORRELATION_HEADER, correlationId);
            exchange.getAttributes().put(CLIENT_PATH_ATTR, exchange.getRequest().getPath().value());
            ServerWebExchange mutated = exchange.mutate().request(request).build();
            return chain.filter(mutated).doFinally(signal -> access.info("{} {} {} {}ms cid={}",
                    request.getMethod(), request.getPath().value(),   // path only: query strings may carry tokens
                    mutated.getResponse().getStatusCode() == null ? 0 : mutated.getResponse().getStatusCode().value(),
                    (System.nanoTime() - start) / 1_000_000, correlationId));
        }

        @Override
        public int getOrder() {
            return Ordered.HIGHEST_PRECEDENCE;
        }
    }

    /** Adds the real client address for the downstream service (services trust X-Forwarded-For only from proxies). */
    @Bean
    GlobalFilter forwardedForFilter() {
        return new ForwardedFor();
    }

    static final class ForwardedFor implements GlobalFilter, Ordered {
        @Override
        public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {
            String ip = clientIp(exchange);
            if (ip == null) {
                return chain.filter(exchange);
            }
            ServerHttpRequest request = exchange.getRequest().mutate().headers(h -> h.set("X-Forwarded-For", ip)).build();
            return chain.filter(exchange.mutate().request(request).build());
        }

        @Override
        public int getOrder() {
            return Ordered.HIGHEST_PRECEDENCE + 10;
        }
    }

    /** Rate limits are keyed by the client address seen by the gateway. */
    @Bean
    KeyResolver ipKeyResolver() {
        return exchange -> Mono.justOrEmpty(clientIp(exchange));
    }

    static String clientIp(ServerWebExchange exchange) {
        InetSocketAddress remote = exchange.getRequest().getRemoteAddress();
        if (remote == null) {
            return null;
        }
        return remote.getAddress() != null ? remote.getAddress().getHostAddress() : remote.getHostString();
    }
}
