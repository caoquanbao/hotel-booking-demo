package com.hotelbooking.renter;

import com.hotelbooking.common.events.EventEnvelope;
import com.hotelbooking.renter.bookings.BookingEventsConsumer;
import com.hotelbooking.renter.catalog.CatalogEventsConsumer;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicLong;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@Import(TestInfrastructure.class)
public abstract class IntegrationTestBase {

    protected static final ZoneId VN = ZoneId.of("Asia/Ho_Chi_Minh");
    private static final AtomicLong SEQ = new AtomicLong(1_000_000);

    @LocalServerPort
    protected int port;
    @Autowired
    protected JdbcTemplate jdbc;
    @Autowired
    protected JsonMapper json;
    @Autowired
    protected CatalogEventsConsumer catalogConsumer;
    @Autowired
    protected BookingEventsConsumer bookingConsumer;

    protected final HttpClient http = HttpClient.newHttpClient();

    public record Res(int status, JsonNode body) {
    }

    // ------------------------------------------------------------------ identities

    protected static long nextId() {
        return SEQ.incrementAndGet();
    }

    protected static String ownerToken(long userId) {
        return TestInfrastructure.token(userId, "owner" + userId + "@example.com", "OWNER");
    }

    protected static String userToken(long userId) {
        return TestInfrastructure.token(userId, "user" + userId + "@example.com", "USER");
    }

    protected static String adminToken() {
        return TestInfrastructure.token(7, "admin@example.com", "ADMIN");
    }

    // ------------------------------------------------------------------ fixtures

    /** Unique city per test keeps auctions independent. */
    protected static String city() {
        return "City-" + UUID.randomUUID().toString().substring(0, 8);
    }

    protected long hotel(Long owner, String city, double rating, int reviews) {
        long id = nextId();
        jdbc.update("""
                INSERT INTO hotels (hotel_id, external_code, owner_user_id, name, location, rating, review_count, updated_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, NOW(3))""", id, "H-" + id, owner, "Hotel " + id, city, rating, reviews);
        return id;
    }

    protected long campaign(long owner, long hotelId, long bid, long budget) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("hotelId", hotelId);
        body.put("bidPrice", bid);
        body.put("dailyBudget", budget);
        body.put("startTime", Instant.now().minus(1, ChronoUnit.HOURS).toString());
        body.put("endTime", Instant.now().plus(7, ChronoUnit.DAYS).toString());
        Res r = post("/ads/campaigns", body, ownerToken(owner));
        if (r.status() != 200) {
            throw new AssertionError("campaign creation failed: " + r.status() + " " + r.body());
        }
        return r.body().get("id").asLong();
    }

    protected java.math.BigDecimal balance(long campaignId) {
        return jdbc.queryForObject("SELECT balance FROM campaign_wallets WHERE campaign_id = ?", java.math.BigDecimal.class, campaignId);
    }

    protected EventEnvelope envelope(String type, String aggregateType, Object aggregateId, Map<String, Object> payload) {
        return new EventEnvelope(UUID.randomUUID().toString(), type, 1, Instant.now(), "test", null, null, aggregateType,
                String.valueOf(aggregateId), json.valueToTree(payload));
    }

    protected Map<String, Object> bookingPayload(long bookingId, long hotelId, LocalDate checkIn, LocalDate checkOut, String finalPrice,
                                                 String commission, String hotelPayout, String status) {
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("bookingId", bookingId);
        p.put("userId", 42);
        p.put("hotelId", hotelId);
        p.put("roomTypeId", 1);
        p.put("checkIn", checkIn.toString());
        p.put("checkOut", checkOut.toString());
        p.put("nights", 1);
        p.put("rooms", 1);
        p.put("currency", "VND");
        p.put("finalPrice", finalPrice);
        p.put("commissionAmount", commission);
        p.put("hotelPayout", hotelPayout);
        p.put("status", status);
        return p;
    }

    protected static LocalDate today() {
        return LocalDate.now(VN);
    }

    protected static Timestamp ts(Instant instant) {
        return Timestamp.from(instant);
    }

    // ------------------------------------------------------------------ HTTP

    protected Res post(String path, Object body, String bearer) {
        HttpRequest.Builder b = HttpRequest.newBuilder(uri(path)).header("Content-Type", "application/json")
                .POST(body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body)));
        if (bearer != null) {
            b.header("Authorization", "Bearer " + bearer);
        }
        return send(b.build());
    }

    protected Res get(String path, String bearer) {
        HttpRequest.Builder b = HttpRequest.newBuilder(uri(path)).GET();
        if (bearer != null) {
            b.header("Authorization", "Bearer " + bearer);
        }
        return send(b.build());
    }

    protected Res send(HttpRequest request) {
        try {
            HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
            JsonNode body = response.body() == null || response.body().isBlank() ? json.createObjectNode() : json.readTree(response.body());
            return new Res(response.statusCode(), body);
        } catch (Exception ex) {
            throw new IllegalStateException(ex);
        }
    }

    protected URI uri(String path) {
        return URI.create("http://localhost:" + port + path);
    }

    // ------------------------------------------------------------------ concurrency

    @FunctionalInterface
    protected interface ThrowingFunction<T> {
        T apply(int i) throws Exception;
    }

    protected static <T> List<T> race(int threads, ThrowingFunction<T> task) throws Exception {
        CountDownLatch start = new CountDownLatch(1);
        List<Future<T>> futures = new ArrayList<>();
        try (ExecutorService pool = Executors.newFixedThreadPool(threads)) {
            for (int i = 0; i < threads; i++) {
                final int n = i;
                futures.add(pool.submit((Callable<T>) () -> {
                    start.await();
                    return task.apply(n);
                }));
            }
            start.countDown();
            List<T> results = new ArrayList<>();
            for (Future<T> f : futures) {
                results.add(f.get());
            }
            return results;
        }
    }
}
