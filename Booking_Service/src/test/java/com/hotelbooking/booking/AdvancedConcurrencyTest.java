package com.hotelbooking.booking;

import com.hotelbooking.booking.payment.PaymentCallbackService;
import com.hotelbooking.booking.payment.PaymentCallbackService.Outcome;
import com.hotelbooking.booking.payment.PaymentGateways;
import com.hotelbooking.booking.payment.PaymentProvider;
import com.hotelbooking.booking.payment.PaymentRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import tools.jackson.databind.JsonNode;

import java.sql.Date;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static com.hotelbooking.booking.ConcurrencyTest.race;
import static org.assertj.core.api.Assertions.assertThat;

/** Final-acceptance concurrency scenarios (owner request 2026-12-19), all through real HTTP against MySQL. */
class AdvancedConcurrencyTest extends IntegrationTestBase {

    @Autowired
    PaymentGateways gateways;
    @Autowired
    PaymentRepository payments;
    @Autowired
    PaymentCallbackService callbacks;

    private static Map<Integer, Long> histogram(List<Integer> statuses) {
        return statuses.stream().collect(Collectors.groupingBy(Function.identity(), Collectors.counting()));
    }

    @Test
    void oneThousandRequestsCompeteForTenRooms() throws Exception {
        long hotel = hotel(null, "Hanoi");
        long rt = roomType(hotel, 500_000);
        inventory(rt, 1, 3, 10);
        List<Integer> statuses = race(1000, i -> post("/api/customer/bookings", bookingBody(hotel, rt, 1, 2, 1, "VNPAY"),
                userToken(newUserId())).status());
        Map<Integer, Long> h = histogram(statuses);
        assertThat(h).as("only 200 (won) and 409 (sold out); no 5xx, no timeouts").containsOnlyKeys(200, 409);
        assertThat(h.get(200)).isEqualTo(10);
        assertThat(h.get(409)).isEqualTo(990);
        assertThat(reserved(rt, today().plusDays(1))).isEqualTo(10);
        assertThat(reserved(rt, today().plusDays(2))).isEqualTo(10);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM bookings WHERE room_type_id = ?", Long.class, rt)).isEqualTo(10);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM payments p JOIN bookings b ON b.id = p.booking_id WHERE b.room_type_id = ?",
                Long.class, rt)).isEqualTo(10);
    }

    @Test
    void multiRoomMultiNightBookingsNeverOversellAnyNight() throws Exception {
        long hotel = hotel(null, "Hanoi");
        long rt = roomType(hotel, 400_000);
        inventory(rt, 1, 6, 7);
        // 60 customers want 3 rooms for 4 nights; overlapping ranges starting on day 1..3
        List<Integer> statuses = race(60, i -> post("/api/customer/bookings", bookingBody(hotel, rt, 1 + i % 3, 4, 3, "MOMO"),
                userToken(newUserId())).status());
        assertThat(histogram(statuses)).containsOnlyKeys(200, 409);
        List<Map<String, Object>> booked = jdbc.queryForList("SELECT check_in, check_out, rooms FROM bookings WHERE room_type_id = ?", rt);
        for (int d = 1; d <= 6; d++) {
            Date night = Date.valueOf(today().plusDays(d));
            int expected = booked.stream()
                    .filter(b -> !((Date) b.get("check_in")).after(night) && ((Date) b.get("check_out")).after(night))
                    .mapToInt(b -> ((Number) b.get("rooms")).intValue()).sum();
            assertThat(reserved(rt, night.toLocalDate())).as("night +" + d + " matches the bookings that cover it").isEqualTo(expected);
            assertThat(expected).as("night +" + d + " never above 7 rooms").isLessThanOrEqualTo(7);
        }
        assertThat(booked).as("2 bookings of 3 rooms fit on the busiest night").hasSizeBetween(2, 4);
        assertThat(booked).allSatisfy(b -> assertThat(((Number) b.get("rooms")).intValue()).isEqualTo(3));
    }

    @Test
    void rangeWithOneNightShortReservesNothing() throws Exception {
        long hotel = hotel(null, "Hanoi");
        long rt = roomType(hotel, 400_000);
        inventory(rt, 1, 5, 5);
        jdbc.update("UPDATE room_inventory SET total_rooms = 1 WHERE room_type_id = ? AND stay_date = ?", rt, Date.valueOf(today().plusDays(3)));
        String token = userToken(newUserId());

        Res tooMany = post("/api/customer/bookings", bookingBody(hotel, rt, 1, 4, 2, "VNPAY"), token);
        assertThat(tooMany.status()).isEqualTo(409);
        IntStream.rangeClosed(1, 5).forEach(d -> assertThat(reserved(rt, today().plusDays(d))).as("night +" + d).isZero());
        Res missingNight = post("/api/customer/bookings", bookingBody(hotel, rt, 3, 4, 1, "VNPAY"), token);
        assertThat(missingNight.status()).as("night +6 has no inventory row at all").isEqualTo(409);
        IntStream.rangeClosed(1, 5).forEach(d -> assertThat(reserved(rt, today().plusDays(d))).isZero());

        // 20 concurrent single-room requests over the short night: exactly one wins, other nights consistent
        List<Integer> statuses = race(20, i -> post("/api/customer/bookings", bookingBody(hotel, rt, 2, 3, 1, "VNPAY"),
                userToken(newUserId())).status());
        assertThat(histogram(statuses)).containsEntry(200, 1L).containsEntry(409, 19L);
        assertThat(reserved(rt, today().plusDays(1))).isZero();
        assertThat(reserved(rt, today().plusDays(2))).isEqualTo(1);
        assertThat(reserved(rt, today().plusDays(3))).isEqualTo(1);
        assertThat(reserved(rt, today().plusDays(4))).isEqualTo(1);
        assertThat(reserved(rt, today().plusDays(5))).isZero();
    }

    @Test
    void oneHundredDuplicateCallbacksConfirmOnceAndMixedResultsCannotUndoIt() throws Exception {
        long hotel = hotel(null, "Hanoi");
        long rt = roomType(hotel, 500_000);
        inventory(rt, 1, 3, 2);
        JsonNode b = book(userToken(newUserId()), bookingBody(hotel, rt, 1, 2, 1, "VNPAY"));
        long id = b.get("bookingId").asLong();
        var payment = payments.findByOrderId(b.get("paymentOrderId").asString()).orElseThrow();
        Map<String, String> ok = gateways.get(PaymentProvider.VNPAY).simulateCallback(payment, true);
        Map<String, String> fail = gateways.get(PaymentProvider.VNPAY).simulateCallback(payment, false);

        // 100 success replays race with 20 failure callbacks for the same order
        List<Outcome> outcomes = race(120, i -> callbacks.handle(PaymentProvider.VNPAY, i < 100 ? ok : fail));
        String status = bookingStatus(id);
        long confirmed = outcomes.stream().filter(o -> o == Outcome.CONFIRMED).count();
        long failed = outcomes.stream().filter(o -> o == Outcome.FAILED).count();
        assertThat(confirmed + failed).as("exactly one callback decides the order").isEqualTo(1);
        if (status.equals("CONFIRMED")) {
            assertThat(paymentStatus(id)).isEqualTo("SUCCEEDED");
            assertThat(reserved(rt, today().plusDays(1))).isEqualTo(1);
            assertThat(outboxCount("booking.confirmed", id)).isEqualTo(1);
        } else {
            // failure won first: later successes are money for a dead order -> one full refund, rooms not held
            assertThat(status).isEqualTo("PAYMENT_FAILED");
            assertThat(paymentStatus(id)).isEqualTo("REFUND_PENDING");
            assertThat(reserved(rt, today().plusDays(1))).isZero();
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM refunds WHERE booking_id = ?", Long.class, id)).isEqualTo(1);
        }
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM payment_callbacks WHERE order_id = ?", Long.class,
                b.get("paymentOrderId").asString())).isEqualTo(120);
        assertThat(outcomes).doesNotContain(Outcome.AMOUNT_MISMATCH, Outcome.ORDER_NOT_FOUND);
    }
}
