package com.hotelbooking.renter;

import com.hotelbooking.common.events.EventEnvelope;
import com.hotelbooking.common.messaging.EventTopology;
import com.hotelbooking.renter.payout.PayoutService;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Autowired;
import tools.jackson.databind.JsonNode;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

class ReadModelAndPayoutTest extends IntegrationTestBase {

    @Autowired
    RabbitTemplate rabbit;
    @Autowired
    PayoutService payouts;

    private void publish(EventEnvelope envelope) {
        MessageProperties props = new MessageProperties();
        props.setContentType(MessageProperties.CONTENT_TYPE_JSON);
        rabbit.send(EventTopology.EXCHANGE, envelope.eventType(),
                new Message(json.writeValueAsString(envelope).getBytes(StandardCharsets.UTF_8), props));
    }

    private void completedBooking(long bookingId, long hotelId, LocalDate checkOut, String price, String commission, String payout) {
        bookingConsumer.handle(envelope("booking.confirmed", "Booking", bookingId,
                bookingPayload(bookingId, hotelId, checkOut.minusDays(1), checkOut, price, commission, payout, "CONFIRMED")));
        bookingConsumer.handle(envelope("booking.completed", "Booking", bookingId,
                bookingPayload(bookingId, hotelId, checkOut.minusDays(1), checkOut, price, commission, payout, "COMPLETED")));
    }

    // ---------------------------------------------------------------- read models over the real broker

    @Test
    void catalogAndBookingEventsArriveThroughRabbitMq() {
        long owner = nextId();
        long hotelId = nextId();
        publish(envelope("catalog.hotel.upserted", "Hotel", hotelId,
                Map.of("hotelId", hotelId, "externalCode", "HX-" + hotelId, "ownerUserId", owner, "name", "Sea View", "location", "Da Nang")));
        await().atMost(Duration.ofSeconds(20)).until(() ->
                jdbc.queryForObject("SELECT COUNT(*) FROM hotels WHERE hotel_id = ?", Long.class, hotelId) == 1);

        long bookingId = nextId();
        EventEnvelope confirmed = envelope("booking.confirmed", "Booking", bookingId,
                bookingPayload(bookingId, hotelId, today().plusDays(3), today().plusDays(4), "1000000.00", "300000.00", "700000.00", "CONFIRMED"));
        publish(confirmed);
        publish(confirmed);   // redelivery
        await().atMost(Duration.ofSeconds(20)).until(() ->
                jdbc.queryForObject("SELECT COUNT(*) FROM owner_notifications WHERE booking_id = ?", Long.class, bookingId) == 1);
        assertThat(jdbc.queryForObject("SELECT status FROM booking_records WHERE booking_id = ?", String.class, bookingId)).isEqualTo("CONFIRMED");

        // the owner (and only the owner) sees the notification
        JsonNode list = get("/renter/notifications?hotelId=" + hotelId, ownerToken(owner)).body();
        assertThat(list.size()).isEqualTo(1);
        assertThat(list.get(0).get("bookingId").asLong()).isEqualTo(bookingId);
        assertThat(list.get(0).get("message").asString()).isEqualTo("You have a new booking. Payment completed.");
        assertThat(get("/renter/notifications?hotelId=" + hotelId, ownerToken(nextId())).status()).isEqualTo(403);
        long notificationId = list.get(0).get("id").asLong();
        assertThat(post("/renter/notifications/" + notificationId + "/read?hotelId=" + hotelId, null, ownerToken(owner)).status()).isEqualTo(204);
        assertThat(get("/renter/notifications?hotelId=" + hotelId, ownerToken(owner)).body().get(0).get("isRead").asBoolean()).isTrue();

        // a poison message goes to the DLQ instead of blocking the queue
        MessageProperties props = new MessageProperties();
        rabbit.send(EventTopology.EXCHANGE, "booking.confirmed", new Message("not json".getBytes(StandardCharsets.UTF_8), props));
        await().atMost(Duration.ofSeconds(20)).until(() -> {
            Message m = rabbit.receive("renter.booking-events.dlq");
            return m != null && new String(m.getBody(), StandardCharsets.UTF_8).equals("not json");
        });
    }

    @Test
    void readModelsAreIdempotentAndOrderTolerant() {
        long hotelId = nextId();
        catalogConsumer.handle(envelope("catalog.hotel.rating_updated", "Hotel", hotelId, Map.of("hotelId", hotelId, "rating", 4.2, "reviewCount", 5)));
        catalogConsumer.handle(envelope("catalog.hotel.rating_updated", "Hotel", hotelId, Map.of("hotelId", hotelId, "rating", 3.0, "reviewCount", 3)));
        catalogConsumer.handle(envelope("catalog.hotel.upserted", "Hotel", hotelId,
                Map.of("hotelId", hotelId, "externalCode", "H", "ownerUserId", 5, "name", "Late Hotel", "location", "Hue")));
        Map<String, Object> hotel = jdbc.queryForMap("SELECT name, rating, review_count, owner_user_id FROM hotels WHERE hotel_id = ?", hotelId);
        assertThat(hotel.get("name")).isEqualTo("Late Hotel");
        assertThat((Double) hotel.get("rating")).isEqualTo(4.2);               // the older (3 reviews) update did not win
        assertThat(((Number) hotel.get("review_count")).intValue()).isEqualTo(5);

        long bookingId = nextId();
        Map<String, Object> completed = bookingPayload(bookingId, hotelId, today().minusDays(10), today().minusDays(9), "500.00", "150.00", "350.00", "COMPLETED");
        bookingConsumer.handle(envelope("booking.completed", "Booking", bookingId, completed));
        bookingConsumer.handle(envelope("booking.confirmed", "Booking", bookingId,
                bookingPayload(bookingId, hotelId, today().minusDays(10), today().minusDays(9), "500.00", "150.00", "350.00", "CONFIRMED")));
        assertThat(jdbc.queryForObject("SELECT status FROM booking_records WHERE booking_id = ?", String.class, bookingId)).isEqualTo("COMPLETED");

        long cancelledId = nextId();
        Map<String, Object> cancelled = bookingPayload(cancelledId, hotelId, today().plusDays(5), today().plusDays(6), "500.00", "150.00", "350.00", "REFUND_PENDING");
        cancelled.put("previousStatus", "CONFIRMED");
        bookingConsumer.handle(envelope("booking.cancelled", "Booking", cancelledId, cancelled));
        assertThat(jdbc.queryForObject("SELECT status FROM booking_records WHERE booking_id = ?", String.class, cancelledId)).isEqualTo("REFUND_PENDING");
        // cancelling an unpaid booking is irrelevant for partners
        long unpaid = nextId();
        Map<String, Object> unpaidCancel = bookingPayload(unpaid, hotelId, today().plusDays(5), today().plusDays(6), "500.00", "150.00", "350.00", "CANCELLED");
        unpaidCancel.put("previousStatus", "PENDING_PAYMENT");
        bookingConsumer.handle(envelope("booking.cancelled", "Booking", unpaid, unpaidCancel));
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM booking_records WHERE booking_id = ?", Long.class, unpaid)).isZero();
    }

    // ---------------------------------------------------------------- payouts

    @Test
    void payoutUsesBookingSnapshotAndPaysEachBookingOnce() throws Exception {
        long owner = nextId();
        long hotelId = hotel(owner, city(), 4, 1);
        long b1 = nextId(), b2 = nextId(), recent = nextId(), refunded = nextId();
        completedBooking(b1, hotelId, today().minusDays(8), "1000000.00", "250000.00", "750000.00");   // commission snapshot 25%, not 30%
        completedBooking(b2, hotelId, today().minusDays(7), "400000.00", "120000.00", "280000.00");
        completedBooking(recent, hotelId, today().minusDays(6), "999.00", "1.00", "998.00");           // too recent (rule: 7 days)
        Map<String, Object> cancelled = bookingPayload(refunded, hotelId, today().minusDays(20), today().minusDays(19), "5.00", "1.00", "4.00", "REFUND_PENDING");
        cancelled.put("previousStatus", "CONFIRMED");
        bookingConsumer.handle(envelope("booking.cancelled", "Booking", refunded, cancelled));

        // concurrent batch runs (e.g. two instances or a manual trigger during the cron) attach each booking once
        List<PayoutService.RunResult> runs = race(4, i -> payouts.run(today()));
        assertThat(runs.stream().mapToInt(PayoutService.RunResult::linesCreated).sum()).isGreaterThanOrEqualTo(2);
        List<Map<String, Object>> lines = jdbc.queryForList("""
                SELECT l.booking_id, l.commission_amount, l.hotel_net_amount, p.status, p.total_amount, p.transfer_reference
                FROM payout_lines l JOIN hotel_payouts p ON p.id = l.payout_id WHERE p.hotel_id = ? ORDER BY l.booking_id""", hotelId);
        assertThat(lines).extracting(m -> ((Number) m.get("booking_id")).longValue()).containsExactly(b1, b2);
        assertThat((BigDecimal) lines.get(0).get("hotel_net_amount")).isEqualByComparingTo("750000");
        assertThat((BigDecimal) lines.get(0).get("commission_amount")).isEqualByComparingTo("250000");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM hotel_payouts WHERE hotel_id = ?", Long.class, hotelId)).isEqualTo(1);
        assertThat((BigDecimal) lines.get(0).get("total_amount")).isEqualByComparingTo("1030000");
        assertThat(lines.get(0).get("status")).isEqualTo("PAID");                                       // SIMULATED transfer in test
        assertThat((String) lines.get(0).get("transfer_reference")).startsWith("SIM-");

        // re-running pays nothing new; the recent booking becomes eligible later
        payouts.run(today());
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM hotel_payouts WHERE hotel_id = ?", Long.class, hotelId)).isEqualTo(1);
        payouts.run(today().plusDays(1));
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM payout_lines l JOIN hotel_payouts p ON p.id = l.payout_id WHERE p.hotel_id = ?",
                Long.class, hotelId)).isEqualTo(3);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM payout_lines WHERE booking_id = ?", Long.class, refunded)).isZero();

        // owners see their own payouts only
        assertThat(get("/renter/payouts?hotelId=" + hotelId, ownerToken(owner)).body().size()).isEqualTo(2);
        assertThat(get("/renter/payouts?hotelId=" + hotelId, ownerToken(nextId())).status()).isEqualTo(403);
        long payoutId = jdbc.queryForObject("SELECT MIN(id) FROM hotel_payouts WHERE hotel_id = ?", Long.class, hotelId);
        assertThat(get("/renter/payouts/" + payoutId, ownerToken(owner)).body().get("lines").size()).isEqualTo(2);
        assertThat(get("/renter/payouts/" + payoutId, ownerToken(nextId())).status()).isEqualTo(403);
    }

    @Test
    void operatorRecordsManualTransfersWithValidTransitions() {
        long owner = nextId();
        long hotelId = hotel(owner, city(), 4, 1);
        jdbc.update("""
                INSERT INTO hotel_payouts (hotel_id, owner_user_id, cutoff_date, total_amount, line_count, status, created_at)
                VALUES (?, ?, ?, 100, 1, 'PENDING', NOW(3))""", hotelId, owner, java.sql.Date.valueOf(today()));
        long id = jdbc.queryForObject("SELECT id FROM hotel_payouts WHERE hotel_id = ?", Long.class, hotelId);
        String ref = "BANK-" + id;

        assertThat(post("/api/admin/payouts/" + id + "/mark-paid", Map.of("transferReference", ref), ownerToken(owner)).status()).isEqualTo(403);
        assertThat(post("/api/admin/payouts/" + id + "/mark-failed", Map.of("reason", "account closed"), adminToken()).body().get("status").asString())
                .isEqualTo("FAILED");
        assertThat(post("/api/admin/payouts/" + id + "/mark-paid", Map.of("transferReference", ref), adminToken()).status()).isEqualTo(409);
        assertThat(post("/api/admin/payouts/" + id + "/retry", null, adminToken()).body().get("status").asString()).isEqualTo("PENDING");
        assertThat(post("/api/admin/payouts/" + id + "/mark-paid", Map.of("transferReference", ref), adminToken()).body().get("status").asString())
                .isEqualTo("PAID");
        assertThat(post("/api/admin/payouts/" + id + "/mark-paid", Map.of("transferReference", ref + "-2"), adminToken()).status()).isEqualTo(409);

        // a bank reference cannot be recorded twice
        jdbc.update("""
                INSERT INTO hotel_payouts (hotel_id, owner_user_id, cutoff_date, total_amount, line_count, status, created_at)
                VALUES (?, ?, ?, 50, 1, 'PENDING', NOW(3))""", hotelId, owner, java.sql.Date.valueOf(today()));
        long second = jdbc.queryForObject("SELECT MAX(id) FROM hotel_payouts WHERE hotel_id = ?", Long.class, hotelId);
        Res dup = post("/api/admin/payouts/" + second + "/mark-paid", Map.of("transferReference", ref), adminToken());
        assertThat(dup.status()).isEqualTo(409);
        assertThat(dup.body().get("code").asString()).isEqualTo("TRANSFER_REFERENCE_USED");
    }
}
