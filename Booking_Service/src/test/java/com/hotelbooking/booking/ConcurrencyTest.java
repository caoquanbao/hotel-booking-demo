package com.hotelbooking.booking;

import com.hotelbooking.booking.booking.BookingCommandService;
import com.hotelbooking.booking.payment.PaymentCallbackService;
import com.hotelbooking.booking.payment.PaymentGateways;
import com.hotelbooking.booking.payment.PaymentProvider;
import com.hotelbooking.booking.payment.PaymentRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import tools.jackson.databind.JsonNode;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.assertj.core.api.Assertions.assertThat;

/** Concurrency scenarios from the master plan (A: last rooms, B: duplicate callbacks, C: cancel races, D: expiry vs payment, E: idempotency). */
class ConcurrencyTest extends IntegrationTestBase {

    @Autowired
    PaymentGateways gateways;
    @Autowired
    PaymentRepository payments;
    @Autowired
    PaymentCallbackService callbacks;
    @Autowired
    BookingCommandService commands;

    @Test
    void scenarioA_manyCustomersRaceForTheLastRooms() throws Exception {
        long hotel = hotel(null, "Hanoi");
        long rt = roomType(hotel, 500_000);
        inventory(rt, 1, 3, 5);
        List<Integer> statuses = race(30, i -> post("/api/customer/bookings", bookingBody(hotel, rt, 1, 2, 1, "VNPAY"),
                userToken(newUserId())).status());
        assertThat(statuses.stream().filter(s -> s == 200).count()).isEqualTo(5);
        assertThat(statuses.stream().filter(s -> s == 409).count()).isEqualTo(25);
        assertThat(reserved(rt, today().plusDays(1))).isEqualTo(5);
        assertThat(reserved(rt, today().plusDays(2))).isEqualTo(5);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM bookings WHERE room_type_id = ?", Long.class, rt)).isEqualTo(5);
    }

    @Test
    void scenarioB_duplicateSuccessCallbacksConfirmOnce() throws Exception {
        long hotel = hotel(null, "Hanoi");
        long rt = roomType(hotel, 500_000);
        inventory(rt, 1, 3, 2);
        JsonNode b = book(userToken(newUserId()), bookingBody(hotel, rt, 1, 1, 1, "MOMO"));
        long id = b.get("bookingId").asLong();
        Map<String, String> ipn = gateways.get(PaymentProvider.MOMO).simulateCallback(payments.findByOrderId(b.get("paymentOrderId").asString()).orElseThrow(), true);

        List<PaymentCallbackService.Outcome> outcomes = race(20, i -> callbacks.handle(PaymentProvider.MOMO, ipn));
        assertThat(outcomes.stream().filter(o -> o == PaymentCallbackService.Outcome.CONFIRMED).count()).isEqualTo(1);
        assertThat(outcomes.stream().filter(o -> o == PaymentCallbackService.Outcome.DUPLICATE).count()).isEqualTo(19);
        assertThat(outboxCount("booking.confirmed", id)).isEqualTo(1);
        assertThat(notificationCount("PAYMENT_SUCCESS", id)).isEqualTo(1);
        assertThat(reserved(rt, today().plusDays(1))).isEqualTo(1);
    }

    @Test
    void scenarioC_concurrentCancelsReleaseOnce() throws Exception {
        long hotel = hotel(null, "Hanoi");
        long rt = roomType(hotel, 500_000);
        inventory(rt, 1, 3, 3);
        long user = newUserId();
        String token = userToken(user);
        book(userToken(newUserId()), bookingBody(hotel, rt, 1, 2, 1, "VNPAY")); // someone else's booking stays
        JsonNode b = book(token, bookingBody(hotel, rt, 1, 2, 2, "VNPAY"));
        long id = b.get("bookingId").asLong();
        assertThat(reserved(rt, today().plusDays(1))).isEqualTo(3);

        List<Integer> statuses = race(15, i -> post("/api/customer/bookings/" + id + "/cancel", null, token).status());
        assertThat(statuses.stream().filter(s -> s == 200).count()).isEqualTo(1);
        assertThat(statuses.stream().filter(s -> s == 409).count()).isEqualTo(14);
        assertThat(reserved(rt, today().plusDays(1))).as("released exactly once").isEqualTo(1);
        assertThat(reserved(rt, today().plusDays(2))).isEqualTo(1);
        assertThat(outboxCount("booking.cancelled", id)).isEqualTo(1);
    }

    @Test
    void scenarioC2_cancelRacingWithPaymentNeverLeaksInventory() throws Exception {
        for (int round = 0; round < 5; round++) {
            long hotel = hotel(null, "Hanoi");
            long rt = roomType(hotel, 500_000);
            inventory(rt, 1, 3, 1);
            long user = newUserId();
            String token = userToken(user);
            JsonNode b = book(token, bookingBody(hotel, rt, 1, 1, 1, "VNPAY"));
            long id = b.get("bookingId").asLong();
            Map<String, String> ipn = gateways.get(PaymentProvider.VNPAY).simulateCallback(payments.findByOrderId(b.get("paymentOrderId").asString()).orElseThrow(), true);

            race(2, i -> i == 0 ? callbacks.handle(PaymentProvider.VNPAY, ipn).name()
                    : String.valueOf(post("/api/customer/bookings/" + id + "/cancel", null, token).status()));
            String status = bookingStatus(id);
            String payment = paymentStatus(id);
            int reserved = reserved(rt, today().plusDays(1));
            // Either the payment won (CONFIRMED, rooms held) and the cancel then cancelled a paid booking (refund),
            // or the cancel won and the late payment became a refund. Rooms are held iff the booking is CONFIRMED.
            assertThat(status).isIn("CONFIRMED", "CANCELLED");
            assertThat(reserved).isEqualTo(status.equals("CONFIRMED") ? 1 : 0);
            if (status.equals("CANCELLED")) {
                assertThat(payment).isIn("REFUND_PENDING", "CANCELLED");
            }
        }
    }

    @Test
    void scenarioD_expiryRacingWithPayment() throws Exception {
        for (int round = 0; round < 5; round++) {
            long hotel = hotel(null, "Hanoi");
            long rt = roomType(hotel, 500_000);
            inventory(rt, 1, 3, 1);
            JsonNode b = book(userToken(newUserId()), bookingBody(hotel, rt, 1, 1, 1, "MOMO"));
            long id = b.get("bookingId").asLong();
            jdbc.update("UPDATE bookings SET hold_expires_at = NOW(3) - INTERVAL 1 SECOND WHERE id = ?", id);
            Map<String, String> ipn = gateways.get(PaymentProvider.MOMO).simulateCallback(payments.findByOrderId(b.get("paymentOrderId").asString()).orElseThrow(), true);

            race(2, i -> i == 0 ? callbacks.handle(PaymentProvider.MOMO, ipn).name() : String.valueOf(commands.expire(id)));
            String status = bookingStatus(id);
            String payment = paymentStatus(id);
            assertThat(status).isIn("CONFIRMED", "EXPIRED");
            if (status.equals("CONFIRMED")) {
                assertThat(payment).isEqualTo("SUCCEEDED");
                assertThat(reserved(rt, today().plusDays(1))).isEqualTo(1);
            } else {
                assertThat(payment).isEqualTo("REFUND_PENDING");
                assertThat(reserved(rt, today().plusDays(1))).isZero();
            }
        }
    }

    @Test
    void scenarioE_concurrentRetriesWithOneIdempotencyKeyCreateOneBooking() throws Exception {
        long hotel = hotel(null, "Hanoi");
        long rt = roomType(hotel, 500_000);
        inventory(rt, 1, 3, 10);
        long user = newUserId();
        String token = userToken(user);
        Map<String, Object> body = bookingBody(hotel, rt, 1, 2, 1, "VNPAY");
        Map<Long, Boolean> ids = new ConcurrentHashMap<>();
        List<Integer> statuses = race(10, i -> {
            Res r = post("/api/customer/bookings", body, token, Map.of("Idempotency-Key", "retry-key-1"));
            if (r.status() == 200) {
                ids.put(r.body().get("bookingId").asLong(), true);
            }
            return r.status();
        });
        assertThat(statuses).allMatch(s -> s == 200);
        assertThat(ids).hasSize(1);
        assertThat(reserved(rt, today().plusDays(1))).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM bookings WHERE user_id = ?", Long.class, user)).isEqualTo(1);
    }

    static <T> List<T> race(int threads, ThrowingFunction<T> task) throws Exception {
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

    @FunctionalInterface
    interface ThrowingFunction<T> {
        T apply(int i) throws Exception;
    }
}
