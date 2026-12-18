package com.hotelbooking.booking;

import com.hotelbooking.booking.booking.BookingCommandService;
import com.hotelbooking.booking.payment.PaymentGateways;
import com.hotelbooking.booking.payment.PaymentProvider;
import com.hotelbooking.booking.payment.PaymentRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import tools.jackson.databind.JsonNode;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

class BookingPaymentFlowTest extends IntegrationTestBase {

    @Autowired
    PaymentGateways gateways;
    @Autowired
    PaymentRepository payments;
    @Autowired
    BookingCommandService commands;

    @Test
    void bookAndPayWithVnpayConfirmsOnceAndEmitsEvents() {
        long hotel = hotel(null, "Hanoi");
        long rt = roomType(hotel, 1_000_000);
        inventory(rt, 1, 10, 5);
        long user = newUserId();

        JsonNode created = book(userToken(user), bookingBody(hotel, rt, 2, 3, 2, "VNPAY"));
        long bookingId = created.get("bookingId").asLong();
        assertThat(created.get("status").asString()).isEqualTo("PENDING_PAYMENT");
        // 1,000,000 x 3 nights x 2 rooms = 6,000,000; promotion 10% -> 5,400,000; tier >= 5,000,000 -> -200,000
        assertThat(created.get("base_price").asLong()).isEqualTo(6_000_000);
        assertThat(created.get("final_price").asLong()).isEqualTo(5_200_000);
        assertThat(created.get("commission").asLong()).isEqualTo(1_800_000);
        assertThat(created.get("hotel_payout").asLong()).isEqualTo(4_200_000);
        assertThat(created.get("paymentUrl").asString()).contains("/api/mock-payments/vnpay/");
        assertThat(reserved(rt, today().plusDays(2))).isEqualTo(2);
        assertThat(reserved(rt, today().plusDays(4))).isEqualTo(2);
        assertThat(reserved(rt, today().plusDays(5))).as("check-out night not reserved").isZero();

        Res paid = completeMockPayment("VNPAY", created.get("paymentOrderId").asString(), "success");
        assertThat(paid.body().get("outcome").asString()).isEqualTo("CONFIRMED");
        assertThat(bookingStatus(bookingId)).isEqualTo("CONFIRMED");
        assertThat(paymentStatus(bookingId)).isEqualTo("SUCCEEDED");
        assertThat(outboxCount("booking.confirmed", bookingId)).isEqualTo(1);
        assertThat(notificationCount("BOOKING_CONFIRMATION", bookingId)).isEqualTo(1);
        assertThat(notificationCount("PAYMENT_SUCCESS", bookingId)).isEqualTo(1);

        Res again = completeMockPayment("VNPAY", created.get("paymentOrderId").asString(), "success");
        assertThat(again.body().get("outcome").asString()).isEqualTo("DUPLICATE");
        assertThat(outboxCount("booking.confirmed", bookingId)).isEqualTo(1);
        assertThat(reserved(rt, today().plusDays(2))).as("rooms stay reserved after payment").isEqualTo(2);
    }

    @Test
    void momoFailureReleasesInventory() {
        long hotel = hotel(null, "HCM");
        long rt = roomType(hotel, 500_000);
        inventory(rt, 1, 5, 3);
        JsonNode created = book(userToken(newUserId()), bookingBody(hotel, rt, 1, 2, 3, "MOMO"));
        long id = created.get("bookingId").asLong();
        assertThat(reserved(rt, today().plusDays(1))).isEqualTo(3);

        Res failed = completeMockPayment("MOMO", created.get("paymentOrderId").asString(), "failed");
        assertThat(failed.body().get("outcome").asString()).isEqualTo("FAILED");
        assertThat(bookingStatus(id)).isEqualTo("PAYMENT_FAILED");
        assertThat(paymentStatus(id)).isEqualTo("FAILED");
        assertThat(reserved(rt, today().plusDays(1))).isZero();
        assertThat(reserved(rt, today().plusDays(2))).isZero();
        assertThat(outboxCount("booking.payment_failed", id)).isEqualTo(1);
    }

    @Test
    void forgedOrTamperedCallbacksChangeNothing() {
        long hotel = hotel(null, "Hanoi");
        long rt = roomType(hotel, 800_000);
        inventory(rt, 1, 5, 2);
        JsonNode created = book(userToken(newUserId()), bookingBody(hotel, rt, 1, 1, 1, "VNPAY"));
        long id = created.get("bookingId").asLong();
        String order = created.get("paymentOrderId").asString();

        // 1. the old attack: unsigned "success"
        Res unsigned = get("/api/payments/vnpay/ipn?vnp_TxnRef=" + order + "&vnp_ResponseCode=00&vnp_TransactionStatus=00&vnp_Amount=72000000", null);
        assertThat(unsigned.body().get("RspCode").asString()).isEqualTo("97");
        Res legacy = post("/api/payments/callback?gateway=VNPAY&result=success&vnp_TxnRef=" + order, null, null);
        assertThat(legacy.status()).isEqualTo(400);

        // 2. a validly signed failure notification turned into success by editing a field
        Map<String, String> ipn = new HashMap<>(gateways.get(PaymentProvider.VNPAY).simulateCallback(payments.findByOrderId(order).orElseThrow(), false));
        ipn.put("vnp_ResponseCode", "00");
        ipn.put("vnp_TransactionStatus", "00");
        assertThat(get("/api/payments/vnpay/ipn?" + query(ipn), null).body().get("RspCode").asString()).isEqualTo("97");

        assertThat(bookingStatus(id)).isEqualTo("PENDING_PAYMENT");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM payment_callbacks WHERE order_id = ? AND signature_valid = FALSE",
                Long.class, order)).isGreaterThanOrEqualTo(2);
    }

    @Test
    void signedCallbackWithWrongAmountIsRejected() {
        long hotel = hotel(null, "Hanoi");
        long rt = roomType(hotel, 800_000);
        inventory(rt, 1, 5, 2);
        JsonNode created = book(userToken(newUserId()), bookingBody(hotel, rt, 1, 1, 1, "VNPAY"));
        String order = created.get("paymentOrderId").asString();
        var payment = payments.findByOrderId(order).orElseThrow();
        payment.setAmount(payment.getAmount().subtract(java.math.BigDecimal.valueOf(1000)));
        Map<String, String> ipn = gateways.get(PaymentProvider.VNPAY).simulateCallback(payment, true); // correctly signed, wrong amount
        assertThat(get("/api/payments/vnpay/ipn?" + query(ipn), null).body().get("RspCode").asString()).isEqualTo("04");
        assertThat(bookingStatus(created.get("bookingId").asLong())).isEqualTo("PENDING_PAYMENT");
    }

    @Test
    void unknownOrderIsReported() {
        var fake = new com.hotelbooking.booking.payment.Payment();
        fake.setOrderId("VNPAY-999999-deadbeef");
        fake.setAmount(java.math.BigDecimal.valueOf(100_000));
        fake.setBookingId(999_999);
        Map<String, String> ipn = gateways.get(PaymentProvider.VNPAY).simulateCallback(fake, true);
        assertThat(get("/api/payments/vnpay/ipn?" + query(ipn), null).body().get("RspCode").asString()).isEqualTo("01");
    }

    @Test
    void expiredHoldReleasesRoomsAndLatePaymentNeedsRefund() {
        long hotel = hotel(null, "Hanoi");
        long rt = roomType(hotel, 700_000);
        inventory(rt, 1, 5, 1);
        JsonNode created = book(userToken(newUserId()), bookingBody(hotel, rt, 1, 2, 1, "MOMO"));
        long id = created.get("bookingId").asLong();
        jdbc.update("UPDATE bookings SET hold_expires_at = NOW(3) - INTERVAL 1 MINUTE WHERE id = ?", id);

        assertThat(commands.expire(id)).isTrue();
        assertThat(commands.expire(id)).as("second run is a no-op").isFalse();
        assertThat(bookingStatus(id)).isEqualTo("EXPIRED");
        assertThat(paymentStatus(id)).isEqualTo("EXPIRED");
        assertThat(reserved(rt, today().plusDays(1))).isZero();

        Res late = completeMockPayment("MOMO", created.get("paymentOrderId").asString(), "success");
        assertThat(late.body().get("outcome").asString()).isEqualTo("LATE_PAYMENT_REFUND");
        assertThat(bookingStatus(id)).as("an expired booking is never revived").isEqualTo("EXPIRED");
        assertThat(paymentStatus(id)).isEqualTo("REFUND_PENDING");
        assertThat(reserved(rt, today().plusDays(1))).isZero();
        long paymentId = jdbc.queryForObject("SELECT id FROM payments WHERE booking_id = ?", Long.class, id);
        assertThat(outboxCount("payment.refund_required", paymentId)).isEqualTo(1);
        assertThat(notificationCount("REFUND_REQUIRED", id)).as("ops are alerted to return the money").isEqualTo(1);
    }

    @Test
    void cancelPendingAndConfirmedBookings() {
        long hotel = hotel(null, "Hanoi");
        long rt = roomType(hotel, 600_000);
        inventory(rt, 1, 10, 4);
        long user = newUserId();
        String token = userToken(user);

        JsonNode pending = book(token, bookingBody(hotel, rt, 1, 2, 1, "VNPAY"));
        Res c1 = post("/api/customer/bookings/" + pending.get("bookingId").asLong() + "/cancel", null, token);
        assertThat(c1.status()).isEqualTo(200);
        assertThat(c1.body().get("data").get("refundRequired").asBoolean()).isFalse();
        assertThat(paymentStatus(pending.get("bookingId").asLong())).isEqualTo("CANCELLED");

        JsonNode confirmed = book(token, bookingBody(hotel, rt, 3, 2, 2, "VNPAY"));
        completeMockPayment("VNPAY", confirmed.get("paymentOrderId").asString(), "success");
        Res otherUser = post("/api/customer/bookings/" + confirmed.get("bookingId").asLong() + "/cancel", null, userToken(newUserId()));
        assertThat(otherUser.status()).as("cannot cancel someone else's booking").isEqualTo(404);
        Res c2 = post("/api/customer/bookings/" + confirmed.get("bookingId").asLong() + "/cancel", null, token);
        assertThat(c2.status()).isEqualTo(200);
        assertThat(c2.body().get("data").get("refundRequired").asBoolean()).isTrue();
        assertThat(paymentStatus(confirmed.get("bookingId").asLong())).isEqualTo("REFUND_PENDING");
        assertThat(notificationCount("REFUND_REQUIRED", confirmed.get("bookingId").asLong())).isEqualTo(1);
        assertThat(reserved(rt, today().plusDays(3))).isZero();
        assertThat(post("/api/customer/bookings/" + confirmed.get("bookingId").asLong() + "/cancel", null, token).status()).isEqualTo(409);
    }

    @Test
    void completedStaysAreMarkedForPayout() {
        long hotel = hotel(null, "Hanoi");
        long rt = roomType(hotel, 600_000);
        inventory(rt, 1, 5, 4);
        JsonNode b = book(userToken(newUserId()), bookingBody(hotel, rt, 1, 1, 1, "VNPAY"));
        long id = b.get("bookingId").asLong();
        completeMockPayment("VNPAY", b.get("paymentOrderId").asString(), "success");
        assertThat(commands.complete(id)).as("stay not finished yet").isFalse();
        jdbc.update("UPDATE bookings SET check_in = ?, check_out = ? WHERE id = ?",
                java.sql.Date.valueOf(today().minusDays(2)), java.sql.Date.valueOf(today().minusDays(1)), id);
        assertThat(commands.complete(id)).isTrue();
        assertThat(bookingStatus(id)).isEqualTo("COMPLETED");
        assertThat(outboxCount("booking.completed", id)).isEqualTo(1);
    }

    @Test
    void invalidRequestsAreRejectedWithoutTouchingInventory() {
        long hotel = hotel(null, "Hanoi");
        long rt = roomType(hotel, 600_000);
        long otherHotel = hotel(null, "HCM");
        inventory(rt, 1, 5, 4);
        String token = userToken(newUserId());

        Map<String, Object> negative = bookingBody(hotel, rt, 1, 2, 1, "VNPAY");
        negative.put("rooms", -5);
        assertThat(post("/api/customer/bookings", negative, token).status()).isEqualTo(400);
        Map<String, Object> zero = bookingBody(hotel, rt, 1, 2, 1, "VNPAY");
        zero.put("rooms", 0);
        assertThat(post("/api/customer/bookings", zero, token).status()).isEqualTo(400);
        Map<String, Object> reversed = bookingBody(hotel, rt, 3, 2, 1, "VNPAY");
        reversed.put("checkOut", today().plusDays(1).toString());
        assertThat(post("/api/customer/bookings", reversed, token).status()).isEqualTo(400);
        assertThat(post("/api/customer/bookings", bookingBody(hotel, rt, -1, 2, 1, "VNPAY"), token).status()).as("past check-in").isEqualTo(400);
        assertThat(post("/api/customer/bookings", bookingBody(otherHotel, rt, 1, 2, 1, "VNPAY"), token).status())
                .as("room type of another hotel").isEqualTo(404);
        assertThat(post("/api/customer/bookings", bookingBody(hotel, rt, 1, 2, 1, "PAYPAL"), token).status()).isEqualTo(400);
        assertThat(post("/api/customer/bookings", bookingBody(hotel, rt, 1, 2, 1, "VNPAY"), null).status()).isEqualTo(401);
        String wrongAudience = TestInfrastructure.tokenFor(1, "x@example.com", "other-api", null, "USER");
        assertThat(post("/api/customer/bookings", bookingBody(hotel, rt, 1, 2, 1, "VNPAY"), wrongAudience).status()).isEqualTo(401);

        for (int d = 1; d <= 3; d++) {
            assertThat(reserved(rt, today().plusDays(d))).isZero();
        }
    }

    @Test
    void partialAvailabilityReservesNothing() {
        long hotel = hotel(null, "Hanoi");
        long rt = roomType(hotel, 600_000);
        inventory(rt, 1, 5, 3);
        jdbc.update("UPDATE room_inventory SET reserved_rooms = 3 WHERE room_type_id = ? AND stay_date = ?", rt,
                java.sql.Date.valueOf(today().plusDays(3)));
        Res r = post("/api/customer/bookings", bookingBody(hotel, rt, 1, 4, 1, "VNPAY"), userToken(newUserId()));
        assertThat(r.status()).isEqualTo(409);
        assertThat(r.body().get("code").asString()).isEqualTo("INSUFFICIENT_INVENTORY");
        assertThat(reserved(rt, today().plusDays(1))).isZero();
        assertThat(reserved(rt, today().plusDays(2))).isZero();
        assertThat(reserved(rt, today().plusDays(4))).isZero();

        Res missingNight = post("/api/customer/bookings", bookingBody(hotel, rt, 4, 5, 1, "VNPAY"), userToken(newUserId()));
        assertThat(missingNight.status()).as("night without inventory row").isEqualTo(409);
        assertThat(reserved(rt, today().plusDays(4))).isZero();
    }

    @Test
    void idempotencyKeyIsScopedPerUserAndBoundToTheRequest() {
        long hotel = hotel(null, "Hanoi");
        long rt = roomType(hotel, 600_000);
        inventory(rt, 1, 5, 5);
        long alice = newUserId();
        long bob = newUserId();
        Map<String, String> key = Map.of("Idempotency-Key", "checkout-123");
        Map<String, Object> body = bookingBody(hotel, rt, 1, 2, 1, "VNPAY");

        Res first = post("/api/customer/bookings", body, userToken(alice), key);
        Res replay = post("/api/customer/bookings", body, userToken(alice), key);
        assertThat(replay.status()).isEqualTo(200);
        assertThat(replay.body().get("bookingId").asLong()).isEqualTo(first.body().get("bookingId").asLong());
        assertThat(reserved(rt, today().plusDays(1))).isEqualTo(1);

        Map<String, Object> different = bookingBody(hotel, rt, 1, 2, 2, "VNPAY");
        assertThat(post("/api/customer/bookings", different, userToken(alice), key).status()).isEqualTo(422);

        Res bobs = post("/api/customer/bookings", body, userToken(bob), key);
        assertThat(bobs.status()).isEqualTo(200);
        assertThat(bobs.body().get("bookingId").asLong()).as("another user's key never returns Alice's booking")
                .isNotEqualTo(first.body().get("bookingId").asLong());
        assertThat(reserved(rt, today().plusDays(1))).isEqualTo(2);
    }

    @Test
    void customerSeesOnlyOwnBookings() {
        long hotel = hotel(null, "Hanoi");
        long rt = roomType(hotel, 600_000);
        inventory(rt, 1, 5, 5);
        long user = newUserId();
        book(userToken(user), bookingBody(hotel, rt, 1, 1, 1, "VNPAY"));
        book(userToken(newUserId()), bookingBody(hotel, rt, 1, 1, 1, "VNPAY"));
        Res mine = get("/api/customer/bookings", userToken(user));
        assertThat(mine.status()).isEqualTo(200);
        assertThat(mine.body().size()).isEqualTo(1);
    }

    static String query(Map<String, String> params) {
        return params.entrySet().stream()
                .map(e -> URLEncoder.encode(e.getKey(), StandardCharsets.UTF_8) + "=" + URLEncoder.encode(e.getValue(), StandardCharsets.UTF_8))
                .collect(Collectors.joining("&"));
    }
}
