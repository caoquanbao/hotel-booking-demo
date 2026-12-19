package com.hotelbooking.gateway;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.cloud.circuitbreaker.resilience4j.ReactiveResilience4JCircuitBreakerFactory;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Resilience4j circuit breaker on a real dead upstream: connection failures turn into a JSON 503, the breaker opens
 * after the minimum number of calls and then answers without touching the network, and it closes again once the
 * service is back (ADR-0013).
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "management.server.port=0",
        "logging.structured.format.console=",
        "management.tracing.sampling.probability=0.0",
        "gateway.circuit-breaker.minimum-calls=4",
        "gateway.circuit-breaker.sliding-window-size=4",
        "gateway.circuit-breaker.open-duration=2s",
        "gateway.circuit-breaker.half-open-calls=1",
        "RATE_LIMIT_ADS_PER_SECOND=1000", "RATE_LIMIT_ADS_BURST=1000"
})
@Import(GatewayIntegrationTest.Infra.class)
class GatewayCircuitBreakerTest {

    static final int RENTER_PORT = freePort();
    static HttpServer renter;

    static int freePort() {
        try (ServerSocket s = new ServerSocket(0)) {
            return s.getLocalPort();
        } catch (Exception ex) {
            throw new IllegalStateException(ex);
        }
    }

    @DynamicPropertySource
    static void routes(DynamicPropertyRegistry registry) {
        registry.add("AUTH_SERVICE_URL", () -> "http://127.0.0.1:" + GatewayIntegrationTest.AUTH.getAddress().getPort());
        registry.add("BOOKING_SERVICE_URL", () -> "http://127.0.0.1:" + GatewayIntegrationTest.BOOKING.getAddress().getPort());
        registry.add("RENTER_SERVICE_URL", () -> "http://127.0.0.1:" + RENTER_PORT);   // nothing listens here yet
    }

    @AfterAll
    static void stop() {
        if (renter != null) {
            renter.stop(0);
        }
    }

    @LocalServerPort
    int port;
    @Autowired
    ReactiveResilience4JCircuitBreakerFactory factory;
    final HttpClient http = HttpClient.newHttpClient();
    final JsonMapper json = JsonMapper.builder().build();

    record Res(int status, JsonNode body, long millis) {
    }

    Res auction() throws Exception {
        long start = System.nanoTime();
        HttpResponse<String> r = http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/ads/auction/run"))
                .header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString("{\"city\":\"Hanoi\"}")).build(),
                HttpResponse.BodyHandlers.ofString());
        return new Res(r.statusCode(), json.readTree(r.body()), (System.nanoTime() - start) / 1_000_000);
    }

    String state() {
        return factory.getCircuitBreakerRegistry().circuitBreaker("renter").getState().name();
    }

    @Test
    void deadUpstreamOpensTheBreakerAndRecoveryClosesIt() throws Exception {
        for (int i = 0; i < 4; i++) {
            Res r = auction();
            assertThat(r.status()).isEqualTo(503);
            assertThat(r.body().get("code").asString()).isEqualTo("SERVICE_UNAVAILABLE");
            assertThat(r.body().get("path").asString()).isEqualTo("/ads/auction/run");
        }
        assertThat(state()).isEqualTo("OPEN");
        long notPermitted = factory.getCircuitBreakerRegistry().circuitBreaker("renter").getMetrics().getNumberOfNotPermittedCalls();
        Res shortCircuited = auction();
        assertThat(shortCircuited.status()).isEqualTo(503);
        assertThat(factory.getCircuitBreakerRegistry().circuitBreaker("renter").getMetrics().getNumberOfNotPermittedCalls())
                .as("answered by the open breaker without calling the upstream").isEqualTo(notPermitted + 1);
        // other services are not affected by renter's breaker
        assertThat(factory.getCircuitBreakerRegistry().getAllCircuitBreakers().stream()
                .filter(cb -> cb.getName().equals("booking")).allMatch(cb -> cb.getState().name().equals("CLOSED"))).isTrue();

        // the service comes back; after the open period one trial call succeeds and closes the breaker
        renter = HttpServer.create(new InetSocketAddress("127.0.0.1", RENTER_PORT), 0);
        renter.createContext("/", exchange -> {
            byte[] bytes = "[]".getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, bytes.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(bytes);
            }
        });
        renter.start();
        Thread.sleep(Duration.ofMillis(2200));
        Res recovered = auction();
        assertThat(recovered.status()).isEqualTo(200);
        assertThat(state()).isEqualTo("CLOSED");
    }
}
