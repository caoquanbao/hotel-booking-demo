package com.hotelbooking.booking;

import com.hotelbooking.booking.booking.BookingCommandService;
import com.hotelbooking.booking.payment.PaymentCallbackService;
import com.hotelbooking.booking.payment.PaymentGateways;
import com.hotelbooking.booking.payment.PaymentProvider;
import com.hotelbooking.booking.payment.PaymentRepository;
import com.hotelbooking.booking.refund.RefundPolicy;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import tools.jackson.databind.JsonNode;

import java.math.BigDecimal;
import java.sql.Date;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/** Refund policy end to end: tiers, audit trail, idempotency under races, no payout for cancelled bookings. */
class RefundIntegrationTest extends IntegrationTestBase {

    @Autowired
    RefundPolicy policy;
    @Autowired
    BookingCommandService commands;
    @Autowired
    PaymentCallbackService callbacks;
    @Autowired
    PaymentGateways gateways;
    @Autowired
    PaymentRepository payments;

    /** First day offset (0..5) whose hotel-local check-in instant lies in [min, max) from now, with a 2-minute margin. */
    private int dayWithHoursBefore(long minHours, long maxHours) {
        for (int d = 0; d <= 5; d++) {
            Duration before = Duration.between(Instant.now(), policy.checkInInstant(today().plusDays(d)));
            if (before.compareTo(Duration.ofHours(minHours).plusMinutes(2)) >= 0
                    && before.compareTo(Duration.ofHours(maxHours).minusMinutes(2)) < 0) {
                return d;
            }
        }
        return -1;
    }

    private JsonNode paidBooking(String token, long hotel, long rt, int fromDay, int nights) {
        JsonNode b = book(token, bookingBody(hotel, rt, fromDay, nights, 1, "VNPAY"));
        assertThat(completeMockPayment("VNPAY", b.get("paymentOrderId").asString(), "success").body().get("outcome").asString())
                .isEqualTo("CONFIRMED");
        return b;
    }

    private Map<String, Object> refundRow(long bookingId) {
        return jdbc.queryForMap("SELECT * FROM refunds WHERE booking_id = ?", bookingId);
    }

    private long refundRows(long bookingId) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM refunds WHERE booking_id = ?", Long.class, bookingId);
    }

    private long paymentId(long bookingId) {
        return jdbc.queryForObject("SELECT id FROM payments WHERE booking_id = ?", Long.class, bookingId);
    }

    @Test
    void cancellationTiersFollowTheConfiguredDemoPolicy() {
        long hotel = hotel(null, "Hanoi");
        long rt = roomType(hotel, 600_000);   // 1 night x 1 room = 600,000 before discounts
        inventory(rt, 0, 8, 5);
        long user = newUserId();
        String token = userToken(user);

        record Case(int day, int percent, String rule) {
        }
        List<Case> cases = new ArrayList<>(List.of(new Case(4, 100, ">=48h:100%")));
        int mid = dayWithHoursBefore(24, 48);
        if (mid >= 0) {
            cases.add(new Case(mid, 50, ">=24h:50%"));
        }
        int late = dayWithHoursBefore(0, 24);
        if (late >= 0) {
            cases.add(new Case(late, 0, "below-smallest-tier:0%"));
        }
        assertThat(cases).as("at least the 100% and one more tier are reachable at any time of day").hasSizeGreaterThanOrEqualTo(2);

        for (Case c : cases) {
            JsonNode b = paidBooking(token, hotel, rt, c.day(), 1);
            long id = b.get("bookingId").asLong();
            BigDecimal paid = b.get("totalAmount").decimalValue();
            JsonNode res = post("/api/customer/bookings/" + id + "/cancel", null, token).body().get("data");
            BigDecimal expectedRefund = paid.multiply(BigDecimal.valueOf(c.percent())).divide(BigDecimal.valueOf(100), 2, java.math.RoundingMode.DOWN);

            assertThat(res.get("refundPercent").asInt()).as("day +" + c.day()).isEqualTo(c.percent());
            assertThat(res.get("refundAmount").decimalValue()).isEqualByComparingTo(expectedRefund);
            assertThat(res.get("retainedAmount").decimalValue()).isEqualByComparingTo(paid.subtract(expectedRefund));
            assertThat(res.get("refundPolicyRule").asString()).isEqualTo(c.rule());
            assertThat(res.get("refundRequired").asBoolean()).isEqualTo(c.percent() > 0);

            Map<String, Object> row = refundRow(id);
            assertThat(row.get("reason_code")).isEqualTo("CUSTOMER_CANCELLATION");
            assertThat((BigDecimal) row.get("refund_amount")).isEqualByComparingTo(expectedRefund);
            assertThat((BigDecimal) row.get("paid_amount")).isEqualByComparingTo(paid);
            assertThat(row.get("status")).isEqualTo(c.percent() > 0 ? "PENDING" : "NOT_REFUNDABLE");
            assertThat(paymentStatus(id)).isEqualTo(c.percent() > 0 ? "REFUND_PENDING" : "SUCCEEDED");
            assertThat(outboxCount("payment.refund_required", paymentId(id))).isEqualTo(c.percent() > 0 ? 1 : 0);
            assertThat(notificationCount("REFUND_REQUIRED", id)).isEqualTo(c.percent() > 0 ? 1 : 0);
            if (c.percent() > 0) {
                String amount = jdbc.queryForObject("""
                        SELECT JSON_UNQUOTE(JSON_EXTRACT(payload, '$.payload.amount')) FROM outbox_events
                        WHERE event_type = 'payment.refund_required' AND aggregate_id = ?""", String.class, String.valueOf(paymentId(id)));
                assertThat(new BigDecimal(amount)).as("event carries the refund, not the paid amount").isEqualByComparingTo(expectedRefund);
            }
            JsonNode view = get("/api/customer/bookings/" + id + "/refund", token).body();
            assertThat(view.get("refundPercent").asInt()).isEqualTo(c.percent());
            assertThat(get("/api/customer/bookings/" + id + "/refund", userToken(newUserId())).status()).isEqualTo(404);
        }
    }

    @Test
    void cancellingAfterCheckInRefundsNothingAndEndedStaysCannotBeCancelled() {
        long hotel = hotel(null, "Hanoi");
        long rt = roomType(hotel, 500_000);
        inventory(rt, -2, 8, 3);
        String token = userToken(newUserId());
        JsonNode b = paidBooking(token, hotel, rt, 1, 2);
        long id = b.get("bookingId").asLong();
        // move the confirmed stay so that it started yesterday (keep inventory counters consistent with the new dates)
        jdbc.update("UPDATE room_inventory SET reserved_rooms = reserved_rooms - 1 WHERE room_type_id = ? AND stay_date IN (?, ?)",
                rt, Date.valueOf(today().plusDays(1)), Date.valueOf(today().plusDays(2)));
        jdbc.update("UPDATE room_inventory SET reserved_rooms = reserved_rooms + 1 WHERE room_type_id = ? AND stay_date IN (?, ?)",
                rt, Date.valueOf(today().minusDays(1)), Date.valueOf(today()));
        jdbc.update("UPDATE bookings SET check_in = ?, check_out = ? WHERE id = ?",
                Date.valueOf(today().minusDays(1)), Date.valueOf(today().plusDays(1)), id);

        JsonNode res = post("/api/customer/bookings/" + id + "/cancel", null, token).body().get("data");
        assertThat(res.get("refundPercent").asInt()).isZero();
        assertThat(res.get("refundPolicyRule").asString()).isEqualTo("after-check-in:0%");
        assertThat(res.get("refundRequired").asBoolean()).isFalse();
        assertThat(paymentStatus(id)).isEqualTo("SUCCEEDED");
        assertThat(refundRow(id).get("status")).isEqualTo("NOT_REFUNDABLE");
        assertThat(reserved(rt, today())).isZero();

        JsonNode ended = paidBooking(token, hotel, rt, 3, 1);
        long endedId = ended.get("bookingId").asLong();
        jdbc.update("UPDATE bookings SET check_in = ?, check_out = ? WHERE id = ?",
                Date.valueOf(today().minusDays(1)), Date.valueOf(today()), endedId);
        Res closed = post("/api/customer/bookings/" + endedId + "/cancel", null, token);
        assertThat(closed.status()).isEqualTo(409);
        assertThat(closed.body().get("code").asString()).isEqualTo("CANCELLATION_WINDOW_CLOSED");
        assertThat(refundRows(endedId)).isZero();
    }

    @Test
    void concurrentCancellationsAndDuplicateCallbacksRecordOneRefund() throws Exception {
        long hotel = hotel(null, "Hanoi");
        long rt = roomType(hotel, 800_000);
        inventory(rt, 1, 8, 2);
        String token = userToken(newUserId());
        JsonNode b = paidBooking(token, hotel, rt, 4, 2);
        long id = b.get("bookingId").asLong();
        Map<String, String> ipn = gateways.get(PaymentProvider.VNPAY)
                .simulateCallback(payments.findByOrderId(b.get("paymentOrderId").asString()).orElseThrow(), true);

        // 10 cancels and 40 replayed success callbacks race each other
        List<Object> results = race(50, i -> i < 10
                ? post("/api/customer/bookings/" + id + "/cancel", null, token).status()
                : callbacks.handle(PaymentProvider.VNPAY, ipn));
        assertThat(results.stream().filter(r -> Integer.valueOf(200).equals(r)).count()).isEqualTo(1);
        assertThat(results.stream().filter(r -> Integer.valueOf(409).equals(r)).count()).isEqualTo(9);
        assertThat(results.stream().filter(r -> r == PaymentCallbackService.Outcome.DUPLICATE).count()).isEqualTo(40);

        assertThat(refundRows(id)).isEqualTo(1);
        assertThat((BigDecimal) refundRow(id).get("refund_amount")).isEqualByComparingTo(b.get("totalAmount").decimalValue());
        assertThat(outboxCount("payment.refund_required", paymentId(id))).isEqualTo(1);
        assertThat(notificationCount("REFUND_REQUIRED", id)).isEqualTo(1);
        assertThat(reserved(rt, today().plusDays(4))).isZero();
        assertThat(reserved(rt, today().plusDays(5))).isZero();
    }

    @Test
    void latePaymentIsRefundedInFullOnceEvenWithOneHundredCallbacks() throws Exception {
        long hotel = hotel(null, "Hanoi");
        long rt = roomType(hotel, 700_000);
        inventory(rt, 1, 5, 1);
        JsonNode b = book(userToken(newUserId()), bookingBody(hotel, rt, 1, 2, 1, "MOMO"));
        long id = b.get("bookingId").asLong();
        jdbc.update("UPDATE bookings SET hold_expires_at = NOW(3) - INTERVAL 1 MINUTE WHERE id = ?", id);
        assertThat(commands.expire(id)).isTrue();
        Map<String, String> ipn = gateways.get(PaymentProvider.MOMO)
                .simulateCallback(payments.findByOrderId(b.get("paymentOrderId").asString()).orElseThrow(), true);

        List<PaymentCallbackService.Outcome> outcomes = race(100, i -> callbacks.handle(PaymentProvider.MOMO, ipn));
        assertThat(outcomes.stream().filter(o -> o == PaymentCallbackService.Outcome.LATE_PAYMENT_REFUND).count()).isEqualTo(1);
        assertThat(outcomes.stream().filter(o -> o == PaymentCallbackService.Outcome.DUPLICATE).count()).isEqualTo(99);
        Map<String, Object> row = refundRow(id);
        assertThat(row.get("reason_code")).isEqualTo("PAID_AFTER_EXPIRY");
        assertThat(row.get("refund_percent")).isEqualTo(100);
        assertThat((BigDecimal) row.get("refund_amount")).isEqualByComparingTo(b.get("totalAmount").decimalValue());
        assertThat(refundRows(id)).isEqualTo(1);
        assertThat(bookingStatus(id)).isEqualTo("EXPIRED");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM payment_callbacks WHERE order_id = ?", Long.class,
                b.get("paymentOrderId").asString())).as("every callback is audited").isEqualTo(100);
    }

    @Test
    void cancelledBookingsNeverBecomePayoutEligible() {
        long hotel = hotel(null, "Hanoi");
        long rt = roomType(hotel, 600_000);
        inventory(rt, 1, 8, 2);
        String token = userToken(newUserId());
        JsonNode b = paidBooking(token, hotel, rt, 4, 1);
        long id = b.get("bookingId").asLong();
        assertThat(post("/api/customer/bookings/" + id + "/cancel", null, token).status()).isEqualTo(200);
        jdbc.update("UPDATE bookings SET check_in = ?, check_out = ? WHERE id = ?",
                Date.valueOf(today().minusDays(3)), Date.valueOf(today().minusDays(2)), id);
        assertThat(commands.complete(id)).as("a cancelled booking is never completed").isFalse();
        assertThat(outboxCount("booking.completed", id)).as("so Renter never sees a payout-eligible event").isZero();
        assertThat(bookingStatus(id)).isEqualTo("CANCELLED");
    }

    @Test
    void operatorsSeeTheRefundQueue() {
        long hotel = hotel(null, "Hanoi");
        long rt = roomType(hotel, 600_000);
        inventory(rt, 1, 8, 2);
        String token = userToken(newUserId());
        long id = paidBooking(token, hotel, rt, 4, 1).get("bookingId").asLong();
        post("/api/customer/bookings/" + id + "/cancel", null, token);
        String admin = TestInfrastructure.token(1, "admin@example.com", "ADMIN");
        Res list = get("/api/admin/refunds?status=PENDING&limit=200", admin);
        assertThat(list.status()).isEqualTo(200);
        boolean found = false;
        for (JsonNode n : list.body()) {
            found |= n.get("bookingId").asLong() == id;
        }
        assertThat(found).isTrue();
        assertThat(get("/api/admin/refunds", token).status()).as("customers cannot list refunds").isEqualTo(403);
        assertThat(get("/api/admin/refunds?status=BOGUS", admin).status()).isEqualTo(400);
    }

    private static <T> List<T> race(int n, ConcurrencyTest.ThrowingFunction<T> task) throws Exception {
        return ConcurrencyTest.race(n, task);
    }
}
