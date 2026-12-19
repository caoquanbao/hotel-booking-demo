package com.hotelbooking.gateway;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.cloud.gateway.config.HttpClientCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.Duration;

/**
 * Upstream HTTP client tuning.
 *
 * <p>Reactor Netty resolves upstream host names with its own DNS resolver and caches answers for the record's TTL
 * (Docker's embedded DNS answers with 600 s). When a service container is restarted it usually gets a new IP, so the
 * gateway kept connecting to the old address for up to ten minutes ("Connection refused" / a different container),
 * found by {@code scripts/resilience-test.sh} R2/R3. Capping the cache TTL makes a restarted service reachable again
 * within seconds; the cost is one extra DNS lookup per host every few seconds.
 */
@Configuration(proxyBeanMethods = false)
public class UpstreamHttpClientConfig {

    @Bean
    HttpClientCustomizer upstreamDnsCacheCustomizer(@Value("${gateway.upstream.dns-cache-ttl:5s}") Duration ttl) {
        return httpClient -> httpClient.resolver(spec -> spec
                .cacheMaxTimeToLive(ttl)
                .cacheNegativeTimeToLive(Duration.ZERO));
    }
}
