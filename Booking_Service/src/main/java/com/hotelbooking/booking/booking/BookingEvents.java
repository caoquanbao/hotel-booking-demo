package com.hotelbooking.booking.booking;

import com.hotelbooking.booking.catalog.HotelRepository;
import com.hotelbooking.booking.catalog.RoomTypeRepository;
import com.hotelbooking.booking.payment.Payment;
import com.hotelbooking.booking.refund.RefundPolicy;
import com.hotelbooking.common.notification.NotificationRequests;
import com.hotelbooking.common.outbox.OutboxWriter;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Integration events and customer notifications for booking state changes. Always called inside the transaction that
 * performed the state change (invariant 5); consumers (Renter, Notification) can never roll it back (invariant 6).
 */
@Component
@RequiredArgsConstructor
public class BookingEvents {

    public static final String CREATED = "booking.created";
    public static final String CONFIRMED = "booking.confirmed";
    public static final String CANCELLED = "booking.cancelled";
    public static final String EXPIRED = "booking.expired";
    public static final String PAYMENT_FAILED = "booking.payment_failed";
    public static final String COMPLETED = "booking.completed";
    public static final String REFUND_REQUIRED = "payment.refund_required";

    private final OutboxWriter outbox;
    private final NotificationRequests notifications;
    private final HotelRepository hotels;
    private final RoomTypeRepository roomTypes;

    public void created(Booking b) {
        outbox.append("Booking", id(b), CREATED, 1, base(b));
    }

    public void confirmed(Booking b, Payment payment) {
        Map<String, Object> p = base(b);
        p.put("roomTypeName", roomTypes.findById(b.getRoomTypeId()).map(rt -> rt.getName()).orElse("RoomType-" + b.getRoomTypeId()));
        p.put("guestName", b.getCustomerEmail());
        p.put("paymentProvider", payment.getProvider().name());
        p.put("paymentOrderId", payment.getOrderId());
        p.put("confirmedAt", b.getConfirmedAt() == null ? Instant.now().toString() : b.getConfirmedAt().toString());
        outbox.append("Booking", id(b), CONFIRMED, 1, p);

        notifications.email("BOOKING_CONFIRMATION", "Booking", id(b), b.getCustomerEmail(), Map.of(
                "bookingCode", id(b),
                "hotelName", hotelName(b),
                "checkInDate", b.getCheckIn().toString(),
                "checkOutDate", b.getCheckOut().toString(),
                "totalAmount", b.getFinalPrice().toPlainString()), "booking-confirmation-booking-" + b.getId());
        notifications.email("PAYMENT_SUCCESS", "Booking", id(b), b.getCustomerEmail(), Map.of(
                "paymentCode", payment.getOrderId(),
                "bookingCode", id(b),
                "amount", payment.getAmount().toPlainString()), "payment-success-booking-" + b.getId());
    }

    public void cancelled(Booking b, BookingStatus previous, boolean refundRequired, String reason) {
        Map<String, Object> p = base(b);
        p.put("previousStatus", previous.name());
        p.put("refundRequired", refundRequired);
        p.put("reason", reason);
        outbox.append("Booking", id(b), CANCELLED, 1, p);
        notifications.email("BOOKING_CANCELLED", "Booking", id(b), b.getCustomerEmail(),
                Map.of("bookingCode", id(b), "reason", reason), "booking-cancelled-booking-" + b.getId());
    }

    public void expired(Booking b) {
        outbox.append("Booking", id(b), EXPIRED, 1, base(b));
        notifications.email("BOOKING_CANCELLED", "Booking", id(b), b.getCustomerEmail(),
                Map.of("bookingCode", id(b), "reason", "Payment was not completed in time"), "booking-cancelled-booking-" + b.getId());
    }

    public void paymentFailed(Booking b, Payment payment, String reason) {
        outbox.append("Booking", id(b), PAYMENT_FAILED, 1, base(b));
        notifications.opsAlert("PAYMENT_FAILED", "Booking", id(b), Map.of(
                "bookingCode", id(b),
                "paymentCode", payment.getOrderId(),
                "amount", payment.getAmount().toPlainString(),
                "reason", reason), "payment-failed-" + payment.getOrderId());
    }

    public void completed(Booking b) {
        Map<String, Object> p = base(b);
        p.put("completedAt", b.getCompletedAt() == null ? Instant.now().toString() : b.getCompletedAt().toString());
        outbox.append("Booking", id(b), COMPLETED, 1, p);
    }

    public void refundRequired(Payment payment, RefundPolicy.Decision d, String reason) {
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("paymentId", payment.getId());
        p.put("bookingId", payment.getBookingId());
        p.put("orderId", payment.getOrderId());
        p.put("provider", payment.getProvider().name());
        p.put("amount", d.refund().toPlainString());          // amount to return to the customer
        p.put("paidAmount", d.paid().toPlainString());
        p.put("refundPercent", d.percent());
        p.put("reasonCode", d.reason().name());
        p.put("policyRule", d.rule());
        p.put("currency", payment.getCurrency());
        p.put("reason", reason);
        outbox.append("Payment", String.valueOf(payment.getId()), REFUND_REQUIRED, 1, p);
        // payment.refund_required has no consumer yet (no provider refund integration): without this alert money that
        // must be returned would only be visible in the refunds table.
        notifications.opsAlert("REFUND_REQUIRED", "Booking", String.valueOf(payment.getBookingId()), Map.of(
                "bookingCode", String.valueOf(payment.getBookingId()),
                "paymentCode", payment.getOrderId(),
                "provider", payment.getProvider().name(),
                "amount", d.refund().toPlainString(),
                "reason", reason + " (" + d.rule() + ")"), "refund-required-" + payment.getOrderId());
    }

    private Map<String, Object> base(Booking b) {
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("bookingId", b.getId());
        p.put("userId", b.getUserId());
        p.put("hotelId", b.getHotelId());
        p.put("roomTypeId", b.getRoomTypeId());
        p.put("checkIn", b.getCheckIn().toString());
        p.put("checkOut", b.getCheckOut().toString());
        p.put("nights", b.getNights());
        p.put("rooms", b.getRooms());
        p.put("currency", b.getCurrency());
        p.put("finalPrice", b.getFinalPrice().toPlainString());
        p.put("commissionAmount", b.getCommissionAmount().toPlainString());
        p.put("hotelPayout", b.getHotelPayout().toPlainString());
        p.put("status", b.getStatus().name());
        return p;
    }

    private String hotelName(Booking b) {
        return hotels.findById(b.getHotelId()).map(h -> h.getName()).orElse("Hotel-" + b.getHotelId());
    }

    private static String id(Booking b) {
        return String.valueOf(b.getId());
    }
}
