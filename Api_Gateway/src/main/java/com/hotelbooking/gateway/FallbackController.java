package com.hotelbooking.gateway;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.cloud.gateway.support.ServerWebExchangeUtils;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ServerWebExchange;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/** Target of the circuit breaker filters: a JSON 503 in the same shape as the services' error bodies. */
@RestController
public class FallbackController {

    private static final Logger log = LoggerFactory.getLogger(FallbackController.class);
    private static final Set<String> SERVICES = Set.of("auth", "booking", "renter");

    @RequestMapping("/fallback/{service}")
    public ResponseEntity<Map<String, Object>> unavailable(@PathVariable("service") String service, ServerWebExchange exchange) {
        String name = SERVICES.contains(service) ? service : "upstream";
        Throwable cause = exchange.getAttribute(ServerWebExchangeUtils.CIRCUITBREAKER_EXECUTION_EXCEPTION_ATTR);
        String clientPath = exchange.getAttribute(EdgeFilters.CLIENT_PATH_ATTR);
        String path = clientPath != null ? clientPath : exchange.getRequest().getPath().value();
        log.warn("Upstream {} unavailable for {}: {}", name, path, cause == null ? "unknown" : cause.getClass().getSimpleName());
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("timestamp", Instant.now().toString());
        body.put("status", 503);
        body.put("code", "SERVICE_UNAVAILABLE");
        body.put("message", "The " + name + " service is temporarily unavailable, retry later");
        body.put("path", path);
        body.put("correlationId", exchange.getRequest().getHeaders().getFirst("X-Correlation-Id"));
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).header("Retry-After", "10")
                .contentType(MediaType.APPLICATION_JSON).body(body);
    }
}
