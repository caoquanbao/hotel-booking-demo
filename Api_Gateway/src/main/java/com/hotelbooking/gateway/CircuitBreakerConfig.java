package com.hotelbooking.gateway;

import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig.SlidingWindowType;
import io.github.resilience4j.timelimiter.TimeLimiterConfig;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.cloud.circuitbreaker.resilience4j.ReactiveResilience4JCircuitBreakerFactory;
import org.springframework.cloud.circuitbreaker.resilience4j.Resilience4JConfigBuilder;
import org.springframework.cloud.client.circuitbreaker.Customizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.Duration;

/**
 * One Resilience4j circuit breaker per upstream service (auth, booking, renter), applied by the route filters in
 * application.yml (ADR-0013). Only connection failures and timeouts count as failures: a 4xx/5xx answer means the
 * service is up and is passed through unchanged. When a service keeps failing the breaker opens and the gateway answers
 * 503 at once (no thread or connection held for the connect/response timeout) until a few trial calls succeed.
 * The time limiter is longer than the HTTP client's response timeout, so slow-but-working calls are never cut by it.
 */
@Configuration(proxyBeanMethods = false)
public class CircuitBreakerConfig {

    @Bean
    Customizer<ReactiveResilience4JCircuitBreakerFactory> upstreamCircuitBreakers(
            @Value("${gateway.circuit-breaker.failure-rate-threshold:50}") float failureRate,
            @Value("${gateway.circuit-breaker.sliding-window-size:20}") int window,
            @Value("${gateway.circuit-breaker.minimum-calls:10}") int minimumCalls,
            @Value("${gateway.circuit-breaker.open-duration:10s}") Duration openDuration,
            @Value("${gateway.circuit-breaker.half-open-calls:3}") int halfOpenCalls,
            @Value("${gateway.circuit-breaker.time-limit:20s}") Duration timeLimit) {
        io.github.resilience4j.circuitbreaker.CircuitBreakerConfig breaker = io.github.resilience4j.circuitbreaker.CircuitBreakerConfig.custom()
                .slidingWindowType(SlidingWindowType.COUNT_BASED)
                .slidingWindowSize(window)
                .minimumNumberOfCalls(minimumCalls)
                .failureRateThreshold(failureRate)
                .waitDurationInOpenState(openDuration)
                .permittedNumberOfCallsInHalfOpenState(halfOpenCalls)
                .automaticTransitionFromOpenToHalfOpenEnabled(false)
                .build();
        TimeLimiterConfig limiter = TimeLimiterConfig.custom().timeoutDuration(timeLimit).cancelRunningFuture(true).build();
        return factory -> factory.configureDefault(id -> new Resilience4JConfigBuilder(id)
                .circuitBreakerConfig(breaker).timeLimiterConfig(limiter).build());
    }
}
