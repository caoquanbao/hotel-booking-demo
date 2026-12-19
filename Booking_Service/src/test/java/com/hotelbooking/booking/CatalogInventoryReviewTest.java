package com.hotelbooking.booking;

import com.hotelbooking.common.messaging.EventTopology;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.MessageBuilder;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Autowired;
import tools.jackson.databind.JsonNode;

import java.nio.charset.StandardCharsets;
import java.sql.Date;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

class CatalogInventoryReviewTest extends IntegrationTestBase {

    @Autowired
    RabbitTemplate rabbit;

    // ---------------------------------------------------------------- partner inventory sync

    Map<String, Object> syncBody(String requestId, long hotelId, long roomTypeId, int fromDay, int toDay, int total, String status,
                                 Map<String, Object> restrictions) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("room_type_id", roomTypeCode(roomTypeId));
        item.put("rate_plan_id", "BAR");
        item.put("date_range", Map.of("start", today().plusDays(fromDay).toString(), "end", today().plusDays(toDay).toString()));
        item.put("total_inventory", total);
        item.put("status", status);
        if (restrictions != null) {
            item.put("restrictions", restrictions);
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("request_id", requestId);
        body.put("schema_version", "1.0");
        body.put("timestamp", Instant.now().toString());
        body.put("timezone", "Asia/Ho_Chi_Minh");
        body.put("hotel_id", hotelCode(hotelId));
        body.put("source", "channel-manager");
        body.put("inventories", List.of(item));
        return body;
    }

    @Test
    void ownerSyncsInventoryAndOthersCannot() {
        long owner = newUserId();
        long hotel = hotel(owner, "Hanoi");
        long rt = roomType(hotel, 900_000);
        String ownerToken = TestInfrastructure.token(owner, "owner@example.com", "OWNER");

        Res ok = post("/api/v1/partners/inventory/sync", syncBody(UUID.randomUUID().toString(), hotel, rt, 1, 5, 6, "OPEN", null), ownerToken);
        assertThat(ok.status()).isEqualTo(200);
        assertThat(ok.body().get("status").asString()).isEqualTo("APPLIED");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM room_inventory WHERE room_type_id = ? AND total_rooms = 6", Long.class, rt)).isEqualTo(5);

        String otherOwner = TestInfrastructure.token(newUserId(), "other@example.com", "OWNER");
        assertThat(post("/api/v1/partners/inventory/sync", syncBody(UUID.randomUUID().toString(), hotel, rt, 1, 5, 9, "OPEN", null), otherOwner).status())
                .isEqualTo(403);
        assertThat(post("/api/v1/partners/inventory/sync", syncBody(UUID.randomUUID().toString(), hotel, rt, 1, 5, 9, "OPEN", null), userToken(newUserId())).status())
                .as("plain customers cannot push inventory").isEqualTo(403);
        assertThat(post("/api/v1/partners/inventory/sync", syncBody(UUID.randomUUID().toString(), hotel, rt, 1, 5, 9, "OPEN", null), null).status())
                .isEqualTo(401);
        String admin = TestInfrastructure.token(newUserId(), "admin@example.com", "ADMIN");
        assertThat(post("/api/v1/partners/inventory/sync", syncBody(UUID.randomUUID().toString(), hotel, rt, 1, 5, 7, "OPEN", null), admin).status())
                .isEqualTo(200);
    }

    @Test
    void syncIsIdempotentAndCannotGoBelowReservedRooms() {
        long owner = newUserId();
        long hotel = hotel(owner, "Hanoi");
        long rt = roomType(hotel, 900_000);
        inventory(rt, 1, 5, 4);
        String ownerToken = TestInfrastructure.token(owner, "owner@example.com", "OWNER");
        book(userToken(newUserId()), bookingBody(hotel, rt, 2, 2, 3, "VNPAY"));

        String requestId = UUID.randomUUID().toString();
        Res below = post("/api/v1/partners/inventory/sync", syncBody(requestId, hotel, rt, 1, 4, 2, "OPEN", null), ownerToken);
        assertThat(below.status()).isEqualTo(409);
        assertThat(below.body().get("code").asString()).isEqualTo("INVENTORY_BELOW_RESERVED");
        assertThat(jdbc.queryForObject("SELECT total_rooms FROM room_inventory WHERE room_type_id = ? AND stay_date = ?", Integer.class,
                rt, Date.valueOf(today().plusDays(1)))).as("whole request rolled back, even valid days").isEqualTo(4);
        assertThat(jdbc.queryForObject("""
                SELECT COUNT(*) FROM outbox_events WHERE event_type = 'notification.requested'
                   AND JSON_UNQUOTE(JSON_EXTRACT(payload, '$.payload.type')) = 'INVENTORY_ABNORMAL'
                   AND JSON_UNQUOTE(JSON_EXTRACT(payload, '$.payload.payload.requestId')) = ?""", Long.class, requestId)).isEqualTo(1);

        String ok = UUID.randomUUID().toString();
        assertThat(post("/api/v1/partners/inventory/sync", syncBody(ok, hotel, rt, 1, 4, 3, "OPEN", null), ownerToken).body().get("status").asString())
                .isEqualTo("APPLIED");
        assertThat(post("/api/v1/partners/inventory/sync", syncBody(ok, hotel, rt, 1, 4, 10, "OPEN", null), ownerToken).body().get("status").asString())
                .isEqualTo("DUPLICATE");
        assertThat(jdbc.queryForObject("SELECT total_rooms FROM room_inventory WHERE room_type_id = ? AND stay_date = ?", Integer.class,
                rt, Date.valueOf(today().plusDays(2)))).isEqualTo(3);
    }

    @Test
    void stopSellAndRestrictionsAreEnforcedBySearchAndBooking() {
        long owner = newUserId();
        long hotel = hotel(owner, "Restricted City");
        long rt = roomType(hotel, 900_000);
        String ownerToken = TestInfrastructure.token(owner, "owner@example.com", "OWNER");
        post("/api/v1/partners/inventory/sync", syncBody(UUID.randomUUID().toString(), hotel, rt, 1, 10, 5, "OPEN", null), ownerToken);
        post("/api/v1/partners/inventory/sync", syncBody(UUID.randomUUID().toString(), hotel, rt, 3, 3, 5, "CLOSED", null), ownerToken);
        post("/api/v1/partners/inventory/sync", syncBody(UUID.randomUUID().toString(), hotel, rt, 6, 6, 5, "OPEN",
                Map.of("min_stay", 3, "closed_to_arrival", false)), ownerToken);
        post("/api/v1/partners/inventory/sync", syncBody(UUID.randomUUID().toString(), hotel, rt, 10, 10, 5, "OPEN",
                Map.of("closed_to_departure", true)), ownerToken);
        post("/api/v1/partners/inventory/sync", syncBody(UUID.randomUUID().toString(), hotel, rt, 1, 1, 5, "OPEN",
                Map.of("max_stay", 1)), ownerToken);
        String token = userToken(newUserId());

        assertThat(post("/api/customer/bookings", bookingBody(hotel, rt, 2, 2, 1, "VNPAY"), token).status()).as("night 3 closed").isEqualTo(409);
        assertThat(post("/api/customer/bookings", bookingBody(hotel, rt, 6, 2, 1, "VNPAY"), token).status()).as("min stay 3").isEqualTo(422);
        assertThat(post("/api/customer/bookings", bookingBody(hotel, rt, 6, 3, 1, "VNPAY"), token).status()).isEqualTo(200);

        JsonNode closed = search("Restricted City", 2, 2, 1);
        assertThat(closed.get(0).get("available").asBoolean()).isFalse();
        JsonNode open = search("Restricted City", 4, 2, 1);
        assertThat(open.get(0).get("available").asBoolean()).isTrue();
        assertThat(search("Restricted City", 6, 2, 1).get(0).get("available").asBoolean()).as("min stay 3 on arrival").isFalse();
        assertThat(search("Restricted City", 6, 3, 1).get(0).get("available").asBoolean()).isTrue();
        assertThat(search("Restricted City", 8, 2, 1).get(0).get("available").asBoolean()).as("departure closed on day 10").isFalse();
        assertThat(search("Restricted City", 8, 1, 1).get(0).get("available").asBoolean()).isTrue();
        assertThat(search("Restricted City", 1, 2, 1).get(0).get("available").asBoolean()).as("max stay 1 on arrival").isFalse();
        assertThat(search("Restricted City", 1, 1, 1).get(0).get("available").asBoolean()).isTrue();
        assertThat(search("Restricted City", 10, 2, 1).get(0).get("available").asBoolean()).as("night 11 has no inventory").isFalse();
    }

    // ---------------------------------------------------------------- search

    JsonNode search(String location, int fromDay, int nights, int rooms) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("location", location);
        body.put("checkIn", today().plusDays(fromDay).toString());
        body.put("checkOut", today().plusDays(fromDay + nights).toString());
        body.put("rooms", rooms);
        Res r = post("/api/customer/hotels/search", body, null);
        assertThat(r.status()).isEqualTo(200);
        return r.body();
    }

    @Test
    void openApiDocumentDescribesThePublicContract() {
        Res docs = get("/v3/api-docs", null);
        assertThat(docs.status()).isEqualTo(200);
        assertThat(docs.body().get("openapi").asString()).startsWith("3.");
        assertThat(docs.body().get("paths").propertyNames()).contains("/api/customer/hotels/search", "/api/customer/bookings",
                "/api/customer/bookings/{id}/cancel", "/api/customer/bookings/{id}/refund", "/api/customer/reviews",
                "/api/payments/vnpay/ipn", "/api/payments/momo/ipn", "/api/v1/partners/inventory/sync", "/api/admin/refunds");
    }

    @Test
    void searchIsPublicReportsAvailabilityAndRanksByRating() {
        String city = "Search City " + UUID.randomUUID().toString().substring(0, 6);
        long good = hotel(null, city);
        long bad = hotel(null, city);
        long rtGood = roomType(good, 1_000_000);
        long rtBad = roomType(bad, 1_000_000);
        long rtNoStock = roomType(bad, 1_000_000);
        inventory(rtGood, 1, 5, 3);
        inventory(rtBad, 1, 5, 3);
        inventory(rtNoStock, 1, 5, 0);
        jdbc.update("INSERT INTO hotel_rating_summary (hotel_id, weighted_sum, weight_sum, rating, review_count) VALUES (?, 9.5, 2, 4.75, 2)", good);
        jdbc.update("INSERT INTO hotel_rating_summary (hotel_id, weighted_sum, weight_sum, rating, review_count) VALUES (?, 2, 2, 1.0, 2)", bad);

        JsonNode results = search(city, 1, 2, 2);
        assertThat(results.size()).isEqualTo(3);
        assertThat(results.get(0).get("hotelId").asLong()).isEqualTo(good);
        List<Boolean> availability = new ArrayList<>();
        results.forEach(r -> availability.add(r.get("available").asBoolean()));
        assertThat(availability).containsExactlyInAnyOrder(true, true, false);
        assertThat(results.get(0).get("estimatedTotal").decimalValue()).isEqualByComparingTo("4000000");

        JsonNode tooMany = search(city, 1, 2, 4);
        tooMany.forEach(r -> assertThat(r.get("available").asBoolean()).isFalse());

        Map<String, Object> paged = new LinkedHashMap<>();
        paged.put("location", city);
        paged.put("checkIn", today().plusDays(1).toString());
        paged.put("checkOut", today().plusDays(2).toString());
        paged.put("size", 2);
        paged.put("page", 1);
        assertThat(post("/api/customer/hotels/search", paged, null).body().size()).isEqualTo(1);
    }

    // ---------------------------------------------------------------- reviews & reviewer read model

    @Test
    void reviewsUpdateTheWeightedRatingAtomically() throws Exception {
        long hotel = hotel(null, "Hanoi");
        List<Integer> statuses = ConcurrencyTest.race(20, i -> post("/api/customer/reviews",
                Map.of("hotelId", hotel, "starRating", 1 + (i % 5), "reviewText", "Review number " + i + " with some unique words " + UUID.randomUUID()),
                userToken(newUserId())).status());
        assertThat(statuses).allMatch(s -> s == 200);
        Map<String, Object> summary = jdbc.queryForMap("SELECT review_count, weight_sum, weighted_sum, rating FROM hotel_rating_summary WHERE hotel_id = ?", hotel);
        Map<String, Object> actual = jdbc.queryForMap("SELECT COUNT(*) AS c, SUM(weight) AS w, SUM(weight * star_rating) AS ws FROM reviews WHERE hotel_id = ?", hotel);
        assertThat(((Number) summary.get("review_count")).longValue()).isEqualTo(20);
        assertThat((Double) summary.get("weight_sum")).isCloseTo(((Number) actual.get("w")).doubleValue(), org.assertj.core.data.Offset.offset(1e-9));
        assertThat((Double) summary.get("weighted_sum")).isCloseTo(((Number) actual.get("ws")).doubleValue(), org.assertj.core.data.Offset.offset(1e-9));
        // one rating event per review for Renter's auction quality; the highest reviewCount carries the final rating
        assertThat(outboxCount("catalog.hotel.rating_updated", hotel)).isEqualTo(20);
        Map<String, Object> last = jdbc.queryForMap("""
                SELECT JSON_EXTRACT(payload, '$.payload.reviewCount') AS c, JSON_EXTRACT(payload, '$.payload.rating') AS r FROM outbox_events
                WHERE event_type = 'catalog.hotel.rating_updated' AND aggregate_id = ?
                ORDER BY CAST(JSON_EXTRACT(payload, '$.payload.reviewCount') AS UNSIGNED) DESC LIMIT 1""", String.valueOf(hotel));
        assertThat(Integer.parseInt(String.valueOf(last.get("c")))).isEqualTo(20);
        assertThat(Double.parseDouble(String.valueOf(last.get("r")))).isCloseTo((Double) summary.get("rating"), org.assertj.core.data.Offset.offset(1e-9));
        assertThat(post("/api/customer/reviews", Map.of("hotelId", hotel, "starRating", 6, "reviewText", "x"), userToken(newUserId())).status()).isEqualTo(400);
        assertThat(post("/api/customer/reviews", Map.of("hotelId", 987654321L, "starRating", 5, "reviewText", "x"), userToken(newUserId())).status()).isEqualTo(404);
        assertThat(post("/api/customer/reviews", Map.of("hotelId", hotel, "starRating", 5, "reviewText", "x"), null).status()).isEqualTo(401);
    }

    @Test
    void verifiedStayAndDuplicateTextPenalty() {
        long hotel = hotel(null, "Hanoi");
        long rt = roomType(hotel, 500_000);
        inventory(rt, 1, 3, 3);
        long user = newUserId();
        String token = userToken(user);
        JsonNode b = book(token, bookingBody(hotel, rt, 1, 1, 1, "VNPAY"));
        completeMockPayment("VNPAY", b.get("paymentOrderId").asString(), "success");

        String text = "Great location friendly staff clean rooms would come back again";
        JsonNode first = post("/api/customer/reviews", Map.of("hotelId", hotel, "starRating", 5, "reviewText", text), token).body();
        JsonNode second = post("/api/customer/reviews", Map.of("hotelId", hotel, "starRating", 5, "reviewText", text), token).body();
        assertThat(jdbc.queryForObject("SELECT verified_stay FROM reviews WHERE id = ?", Boolean.class, first.get("reviewId").asLong())).isTrue();
        assertThat(second.get("trustScore").asDouble()).as("copy-paste review is penalised").isLessThan(first.get("trustScore").asDouble());
        assertThat(jdbc.queryForObject("SELECT total_bookings FROM reviewer_profiles WHERE user_id = ?", Integer.class, user)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT review_count FROM reviewer_profiles WHERE user_id = ?", Integer.class, user)).isEqualTo(2);
    }

    @Test
    void userRegisteredEventBuildsReviewerProfileIdempotently() {
        long userId = newUserId();
        String eventId = UUID.randomUUID().toString();
        Instant registered = Instant.parse("2025-01-15T10:30:00Z");
        String envelope = """
                {"eventId":"%s","eventType":"auth.user.registered","eventVersion":1,"occurredAt":"%s","producer":"auth-service",
                 "aggregateType":"User","aggregateId":"%d",
                 "payload":{"userId":%d,"email":"reg%d@example.com","role":"USER","registeredAt":"%s"}}"""
                .formatted(eventId, registered, userId, userId, userId, registered);
        for (int i = 0; i < 3; i++) {
            rabbit.send(EventTopology.EXCHANGE, "auth.user.registered", MessageBuilder.withBody(envelope.getBytes(StandardCharsets.UTF_8))
                    .setContentType(MessageProperties.CONTENT_TYPE_JSON).build());
        }
        await().atMost(java.time.Duration.ofSeconds(20)).untilAsserted(() ->
                assertThat(jdbc.queryForList("SELECT account_created_at FROM reviewer_profiles WHERE user_id = ?", userId)).hasSize(1));
        assertThat(jdbc.queryForObject("SELECT account_created_at FROM reviewer_profiles WHERE user_id = ?", java.sql.Timestamp.class, userId)
                .toInstant()).isEqualTo(registered);
        await().atMost(java.time.Duration.ofSeconds(10)).untilAsserted(() ->
                assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM processed_events WHERE event_id = ?", Long.class, eventId)).isEqualTo(1));
    }

    @Test
    void poisonMessageGoesToDeadLetterQueue() {
        rabbit.send(EventTopology.EXCHANGE, "auth.user.registered", MessageBuilder.withBody("not json".getBytes(StandardCharsets.UTF_8)).build());
        await().atMost(java.time.Duration.ofSeconds(20)).until(() -> rabbit.receive("booking.auth-events.dlq") != null);
    }
}
