package com.hotelbooking.gateway;

import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.source.ImmutableJWKSet;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;
import org.springframework.security.oauth2.jwt.NimbusReactiveJwtDecoder;
import org.springframework.security.oauth2.jwt.ReactiveJwtDecoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.utility.DockerImageName;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.KeyPairGenerator;
import java.security.interfaces.RSAPrivateKey;
import java.security.interfaces.RSAPublicKey;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "management.server.port=0",
        "logging.structured.format.console=",
        "management.tracing.sampling.probability=0.0",
        "RATE_LIMIT_AUTH_PER_SECOND=1", "RATE_LIMIT_AUTH_BURST=3"
})
@Import(GatewayIntegrationTest.Infra.class)
class GatewayIntegrationTest {

    static final RSAKey KEY;
    static final HttpServer AUTH = stub("auth");
    static final HttpServer BOOKING = stub("booking");
    static final HttpServer RENTER = stub("renter");

    static {
        try {
            KeyPairGenerator gen = KeyPairGenerator.getInstance("RSA");
            gen.initialize(2048);
            var pair = gen.generateKeyPair();
            KEY = new RSAKey.Builder((RSAPublicKey) pair.getPublic()).privateKey((RSAPrivateKey) pair.getPrivate()).keyID("k").build();
        } catch (Exception ex) {
            throw new IllegalStateException(ex);
        }
    }

    /** Downstream stub: echoes which service answered, the path and the headers it received. */
    static HttpServer stub(String name) {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/", exchange -> {
                Map<String, Object> body = new LinkedHashMap<>();
                body.put("service", name);
                body.put("method", exchange.getRequestMethod());
                body.put("path", exchange.getRequestURI().getPath());
                Map<String, String> headers = new LinkedHashMap<>();
                exchange.getRequestHeaders().forEach((k, v) -> headers.put(k.toLowerCase(), String.join(",", v)));
                body.put("headers", headers);
                byte[] bytes = JsonMapper.builder().build().writeValueAsString(body).getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, bytes.length);
                try (OutputStream os = exchange.getResponseBody()) {
                    os.write(bytes);
                }
            });
            server.start();
            return server;
        } catch (IOException ex) {
            throw new IllegalStateException(ex);
        }
    }

    @AfterAll
    static void stopStubs() {
        AUTH.stop(0);
        BOOKING.stop(0);
        RENTER.stop(0);
    }

    @DynamicPropertySource
    static void routes(DynamicPropertyRegistry registry) {
        registry.add("AUTH_SERVICE_URL", () -> "http://127.0.0.1:" + AUTH.getAddress().getPort());
        registry.add("BOOKING_SERVICE_URL", () -> "http://127.0.0.1:" + BOOKING.getAddress().getPort());
        registry.add("RENTER_SERVICE_URL", () -> "http://127.0.0.1:" + RENTER.getAddress().getPort());
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class Infra {
        @Bean
        @ServiceConnection(name = "redis")
        GenericContainer<?> redis() {
            return new GenericContainer<>(DockerImageName.parse("redis:7-alpine")).withExposedPorts(6379);
        }

        @Bean
        @Primary
        ReactiveJwtDecoder testDecoder(GatewayProperties properties) throws Exception {
            NimbusReactiveJwtDecoder decoder = NimbusReactiveJwtDecoder.withPublicKey(KEY.toRSAPublicKey()).build();
            decoder.setJwtValidator(SecurityConfig.validator(properties.getJwt()));
            return decoder;
        }
    }

    @LocalServerPort
    int port;
    @Autowired
    JsonMapper json;
    final HttpClient http = HttpClient.newHttpClient();

    record Res(int status, JsonNode body, HttpResponse<String> raw) {
    }

    static String token(String audience, Instant expiresAt) {
        NimbusJwtEncoder encoder = new NimbusJwtEncoder(new ImmutableJWKSet<>(new JWKSet(KEY)));
        JwtClaimsSet claims = JwtClaimsSet.builder().issuer("hotel-booking-auth").audience(List.of(audience)).subject("5")
                .issuedAt(expiresAt.minusSeconds(600)).expiresAt(expiresAt).id(UUID.randomUUID().toString())
                .claim("roles", List.of("OWNER")).build();
        return encoder.encode(JwtEncoderParameters.from(JwsHeader.with(SignatureAlgorithm.RS256).keyId("k").build(), claims)).getTokenValue();
    }

    static String userToken() {
        return token("hotel-booking-api", Instant.now().plusSeconds(300));
    }

    Res call(String method, String path, String bearer, Map<String, String> headers) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .method(method, "POST".equals(method) ? HttpRequest.BodyPublishers.ofString("{}") : HttpRequest.BodyPublishers.noBody())
                .header("Content-Type", "application/json");
        if (bearer != null) {
            b.header("Authorization", "Bearer " + bearer);
        }
        headers.forEach(b::header);
        HttpResponse<String> r = http.send(b.build(), HttpResponse.BodyHandlers.ofString());
        JsonNode body = r.body() == null || r.body().isBlank() ? json.createObjectNode() : json.readTree(r.body());
        return new Res(r.statusCode(), body, r);
    }

    Res call(String method, String path, String bearer) throws Exception {
        return call(method, path, bearer, Map.of());
    }

    @Test
    void routesEachPathToItsService() throws Exception {
        assertThat(call("GET", "/.well-known/jwks.json", null).body().get("service").asString()).isEqualTo("auth");
        assertThat(call("GET", "/api/users/me", userToken()).body().get("service").asString()).isEqualTo("auth");
        assertThat(call("POST", "/api/customer/hotels/search", null).body().get("service").asString()).isEqualTo("booking");
        assertThat(call("GET", "/api/payments/vnpay/ipn", null).body().get("service").asString()).isEqualTo("booking");
        assertThat(call("POST", "/api/customer/bookings", userToken()).body().get("path").asString()).isEqualTo("/api/customer/bookings");
        assertThat(call("POST", "/ads/auction/run", null).body().get("service").asString()).isEqualTo("renter");
        assertThat(call("POST", "/api/admin/payouts/run", userToken()).body().get("service").asString()).isEqualTo("renter");
        assertThat(call("GET", "/api/admin/refunds", userToken()).body().get("service").asString()).isEqualTo("booking");
        // nothing else is reachable: service actuators, the notification API, unknown paths
        assertThat(call("GET", "/actuator/prometheus", null).status()).isEqualTo(404);
        assertThat(call("POST", "/api/notifications/send", null).status()).isEqualTo(404);
        assertThat(call("GET", "/internal/renter/booking-notification", null).status()).isEqualTo(404);
    }

    @Test
    void protectedPathsNeedAValidTokenAndBadTokensAreRefusedEverywhere() throws Exception {
        assertThat(call("POST", "/api/customer/bookings", null).status()).isEqualTo(401);
        assertThat(call("GET", "/renter/notifications", null).status()).isEqualTo(401);
        assertThat(call("POST", "/api/customer/bookings", "not-a-jwt").status()).isEqualTo(401);
        assertThat(call("POST", "/api/customer/bookings", token("hotel-booking-api", Instant.now().minusSeconds(120))).status()).isEqualTo(401);
        assertThat(call("POST", "/api/customer/bookings", token("someone-else", Instant.now().plusSeconds(300))).status()).isEqualTo(401);
        // a forged token on a public path is refused too (it would otherwise reach the service)
        assertThat(call("POST", "/api/customer/hotels/search", "forged.token.value").status()).isEqualTo(401);

        Res ok = call("POST", "/api/customer/bookings", userToken());
        assertThat(ok.status()).isEqualTo(200);
        assertThat(ok.body().get("headers").get("authorization").asString()).startsWith("Bearer ");   // services re-validate
        // partner service tokens (internal audience) are accepted for partner inventory sync
        assertThat(call("POST", "/api/v1/partners/inventory/sync", token("hotel-booking-internal", Instant.now().plusSeconds(300))).status())
                .isEqualTo(200);
    }

    @Test
    void correlationIdAndClientAddressAreSetByTheGatewayOnly() throws Exception {
        Res generated = call("POST", "/api/customer/hotels/search", null,
                Map.of("X-Forwarded-For", "6.6.6.6", "X-Real-IP", "6.6.6.6", "Forwarded", "for=6.6.6.6"));
        JsonNode headers = generated.body().get("headers");
        String cid = generated.raw().headers().firstValue("X-Correlation-Id").orElseThrow();
        assertThat(headers.get("x-correlation-id").asString()).isEqualTo(cid);
        assertThat(headers.get("x-forwarded-for").asString()).doesNotContain("6.6.6.6").contains("127.0.0.1");
        assertThat(headers.has("x-real-ip")).isFalse();
        assertThat(headers.has("forwarded")).isFalse();

        Res kept = call("POST", "/api/customer/hotels/search", null, Map.of("X-Correlation-Id", "abc-123"));
        assertThat(kept.body().get("headers").get("x-correlation-id").asString()).isEqualTo("abc-123");
        Res unsafe = call("POST", "/api/customer/hotels/search", null, Map.of("X-Correlation-Id", "bad id<script>"));
        assertThat(unsafe.body().get("headers").get("x-correlation-id").asString()).doesNotContain("<");
    }

    @Test
    void sensitiveAuthEndpointsAreRateLimitedPerClient() throws Exception {
        List<Integer> statuses = new ArrayList<>();
        for (int i = 0; i < 8; i++) {
            statuses.add(call("POST", "/api/auth/login", null).status());
        }
        assertThat(statuses.subList(0, 3)).containsOnly(200);
        assertThat(statuses).contains(429);
        // other route groups have their own budget
        assertThat(call("GET", "/.well-known/jwks.json", null).status()).isEqualTo(200);
        // payment IPNs are never rate limited
        for (int i = 0; i < 30; i++) {
            assertThat(call("GET", "/api/payments/vnpay/ipn", null).status()).isEqualTo(200);
        }
    }

    @Test
    void corsAndSecurityHeaders() throws Exception {
        Res preflight = call("OPTIONS", "/api/customer/hotels/search", null,
                Map.of("Origin", "http://localhost:3000", "Access-Control-Request-Method", "POST"));
        assertThat(preflight.status()).isEqualTo(200);
        assertThat(preflight.raw().headers().firstValue("Access-Control-Allow-Origin")).contains("http://localhost:3000");
        Res evil = call("OPTIONS", "/api/customer/hotels/search", null,
                Map.of("Origin", "https://evil.example", "Access-Control-Request-Method", "POST"));
        assertThat(evil.status()).isEqualTo(403);

        HttpResponse<String> r = call("POST", "/api/customer/hotels/search", null).raw();
        assertThat(r.headers().firstValue("X-Content-Type-Options")).contains("nosniff");
        assertThat(r.headers().firstValue("X-Frame-Options")).contains("DENY");
        assertThat(r.headers().firstValue("Referrer-Policy")).contains("no-referrer");
    }
}
