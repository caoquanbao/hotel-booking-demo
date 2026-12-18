package com.hotelbooking.booking;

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
import java.sql.Date;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.IntStream;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@Import(TestInfrastructure.class)
public abstract class IntegrationTestBase {

    protected static final ZoneId VN = ZoneId.of("Asia/Ho_Chi_Minh");
    private static final AtomicLong USER_SEQ = new AtomicLong(10_000);

    @LocalServerPort
    protected int port;
    @Autowired
    protected JdbcTemplate jdbc;
    @Autowired
    protected JsonMapper json;

    protected final HttpClient http = HttpClient.newHttpClient();

    public record Res(int status, JsonNode body) {
    }

    // ------------------------------------------------------------------ fixtures

    protected static LocalDate today() {
        return LocalDate.now(VN);
    }

    protected static long newUserId() {
        return USER_SEQ.incrementAndGet();
    }

    protected static String userToken(long userId) {
        return TestInfrastructure.token(userId, "user" + userId + "@example.com", "USER");
    }

    protected long hotel(Long ownerUserId, String location) {
        String code = "H-" + UUID.randomUUID().toString().substring(0, 8);
        jdbc.update("INSERT INTO hotels (external_code, owner_user_id, name, location) VALUES (?, ?, ?, ?)",
                code, ownerUserId, "Hotel " + code, location);
        return jdbc.queryForObject("SELECT id FROM hotels WHERE external_code = ?", Long.class, code);
    }

    protected String hotelCode(long hotelId) {
        return jdbc.queryForObject("SELECT external_code FROM hotels WHERE id = ?", String.class, hotelId);
    }

    protected long roomType(long hotelId, long pricePerNight) {
        String code = "RT-" + UUID.randomUUID().toString().substring(0, 8);
        jdbc.update("INSERT INTO room_types (hotel_id, external_code, name, base_price_per_night) VALUES (?, ?, ?, ?)",
                hotelId, code, "Room " + code, pricePerNight);
        return jdbc.queryForObject("SELECT id FROM room_types WHERE external_code = ? AND hotel_id = ?", Long.class, code, hotelId);
    }

    protected String roomTypeCode(long roomTypeId) {
        return jdbc.queryForObject("SELECT external_code FROM room_types WHERE id = ?", String.class, roomTypeId);
    }

    /** Inventory rows for days [today+fromDay, today+fromDay+days). */
    protected void inventory(long roomTypeId, int fromDay, int days, int totalRooms) {
        jdbc.batchUpdate("INSERT INTO room_inventory (room_type_id, stay_date, total_rooms) VALUES (?, ?, ?)",
                IntStream.range(fromDay, fromDay + days).mapToObj(d -> new Object[]{roomTypeId, Date.valueOf(today().plusDays(d)), totalRooms}).toList());
    }

    protected int reserved(long roomTypeId, LocalDate date) {
        return jdbc.queryForObject("SELECT reserved_rooms FROM room_inventory WHERE room_type_id = ? AND stay_date = ?",
                Integer.class, roomTypeId, Date.valueOf(date));
    }

    protected Map<String, Object> bookingBody(long hotelId, long roomTypeId, int fromDay, int nights, int rooms, String provider) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("hotelId", hotelId);
        body.put("roomTypeId", roomTypeId);
        body.put("checkIn", today().plusDays(fromDay).toString());
        body.put("checkOut", today().plusDays(fromDay + nights).toString());
        body.put("rooms", rooms);
        body.put("guestCount", rooms);
        body.put("paymentMethod", provider);
        return body;
    }

    protected String bookingStatus(long bookingId) {
        return jdbc.queryForObject("SELECT status FROM bookings WHERE id = ?", String.class, bookingId);
    }

    protected String paymentStatus(long bookingId) {
        return jdbc.queryForObject("SELECT status FROM payments WHERE booking_id = ?", String.class, bookingId);
    }

    protected String orderId(long bookingId) {
        return jdbc.queryForObject("SELECT order_id FROM payments WHERE booking_id = ?", String.class, bookingId);
    }

    protected long outboxCount(String eventType, long aggregateId) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM outbox_events WHERE event_type = ? AND aggregate_id = ?",
                Long.class, eventType, String.valueOf(aggregateId));
    }

    protected long notificationCount(String type, long bookingId) {
        return jdbc.queryForObject("""
                SELECT COUNT(*) FROM outbox_events WHERE event_type = 'notification.requested' AND aggregate_id = ?
                   AND JSON_UNQUOTE(JSON_EXTRACT(payload, '$.payload.type')) = ?""", Long.class, String.valueOf(bookingId), type);
    }

    // ------------------------------------------------------------------ HTTP

    protected Res post(String path, Object body, String bearer) {
        return post(path, body, bearer, Map.of());
    }

    protected Res post(String path, Object body, String bearer, Map<String, String> headers) {
        HttpRequest.Builder b = HttpRequest.newBuilder(uri(path)).header("Content-Type", "application/json")
                .POST(body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body)));
        if (bearer != null) {
            b.header("Authorization", "Bearer " + bearer);
        }
        headers.forEach(b::header);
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

    /** Creates a booking over HTTP and returns the response body (asserting 200). */
    protected JsonNode book(String token, Map<String, Object> body) {
        Res r = post("/api/customer/bookings", body, token);
        if (r.status() != 200) {
            throw new AssertionError("booking failed: " + r.status() + " " + r.body());
        }
        return r.body();
    }

    protected Res completeMockPayment(String provider, String orderId, String result) {
        return post("/api/mock-payments/" + provider.toLowerCase() + "/" + orderId + "/complete?result=" + result, null, null);
    }
}
