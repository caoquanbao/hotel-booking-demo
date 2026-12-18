package com.hotelbooking.booking.booking;

import com.hotelbooking.booking.booking.BookingDtos.CreateBookingRequest;
import com.hotelbooking.booking.booking.BookingDtos.CreateBookingResponse;
import com.hotelbooking.booking.config.BookingProperties;
import com.hotelbooking.booking.payment.Payment;
import com.hotelbooking.booking.payment.PaymentGateways;
import com.hotelbooking.booking.payment.PaymentRepository;
import com.hotelbooking.booking.payment.PaymentStatus;
import com.hotelbooking.common.web.ApiException;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Optional;

/**
 * Non-transactional entry point for booking creation: validation, per-user idempotency and the payment URL (which may
 * call the provider, so it runs after the booking transaction committed).
 * <p>
 * Idempotency: the key is unique per user. Replaying the same key with the same request returns the same booking; the
 * same key with a different request is rejected. Concurrent duplicates are resolved by the unique constraint: the
 * loser's transaction (including its inventory reservation) rolls back and it returns the winner's booking.
 */
@Service
@RequiredArgsConstructor
public class BookingFacade {

    private final BookingCommandService commands;
    private final BookingRepository bookings;
    private final PaymentRepository payments;
    private final PaymentGateways gateways;
    private final BookingProperties properties;

    public CreateBookingResponse create(CreateBookingRequest req, long userId, String email, String idempotencyKey, String clientIp) {
        BookingCommandService.requireValidStay(req, properties);
        String key = normalizeKey(idempotencyKey);
        String hash = requestHash(req);
        if (key != null) {
            Optional<Booking> existing = bookings.findByUserIdAndIdempotencyKey(userId, key);
            if (existing.isPresent()) {
                return replay(existing.get(), hash, clientIp);
            }
        }
        BookingCommandService.Created created;
        try {
            created = commands.create(req, userId, email, key, hash);
        } catch (DataIntegrityViolationException ex) {
            if (key != null) {
                Optional<Booking> winner = bookings.findByUserIdAndIdempotencyKey(userId, key);
                if (winner.isPresent()) {
                    return replay(winner.get(), hash, clientIp);
                }
            }
            throw ex;
        }
        return response(created.booking(), created.payment(), payUrl(created.booking(), created.payment(), clientIp));
    }

    public BookingDtos.PaymentSessionResponse paymentSession(long bookingId, long userId, String clientIp) {
        Booking b = bookings.findById(bookingId).filter(x -> x.getUserId() == userId)
                .orElseThrow(() -> ApiException.notFound("BOOKING_NOT_FOUND", "Booking not found"));
        Payment p = payments.findByBookingId(bookingId).orElseThrow();
        if (b.getStatus() != BookingStatus.PENDING_PAYMENT || p.getStatus() != PaymentStatus.PENDING) {
            throw ApiException.conflict("PAYMENT_NOT_PENDING", "Booking is not awaiting payment");
        }
        return new BookingDtos.PaymentSessionResponse(b.getId(), p.getProvider().name(), p.getOrderId(),
                payUrl(b, p, clientIp), b.getHoldExpiresAt());
    }

    private CreateBookingResponse replay(Booking existing, String hash, String clientIp) {
        if (existing.getRequestHash() != null && !existing.getRequestHash().equals(hash)) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "IDEMPOTENCY_KEY_REUSED",
                    "This Idempotency-Key was already used with a different request");
        }
        Payment p = payments.findByBookingId(existing.getId()).orElseThrow();
        String url = existing.getStatus() == BookingStatus.PENDING_PAYMENT && p.getStatus() == PaymentStatus.PENDING
                ? payUrl(existing, p, clientIp) : null;
        return response(existing, p, url);
    }

    private String payUrl(Booking b, Payment p, String clientIp) {
        return gateways.get(p.getProvider()).createPayUrl(p, clientIp, "Thanh toan booking " + b.getId());
    }

    private static CreateBookingResponse response(Booking b, Payment p, String payUrl) {
        return new CreateBookingResponse(b.getId(), b.getStatus().name(), b.getFinalPrice(),
                b.getBasePrice().longValueExact(), b.getPromotionDiscount().longValueExact(), b.getTierDiscount().longValueExact(),
                b.getFinalPrice().longValueExact(), b.getCommissionAmount().longValueExact(), b.getHotelPayout().longValueExact(),
                b.getCurrency(), p.getProvider().name(), p.getOrderId(), payUrl, b.getHoldExpiresAt());
    }

    private static String normalizeKey(String key) {
        if (key == null || key.isBlank()) {
            return null;
        }
        String trimmed = key.trim();
        if (trimmed.length() > 128) {
            throw ApiException.badRequest("INVALID_IDEMPOTENCY_KEY", "Idempotency-Key must be at most 128 characters");
        }
        return trimmed;
    }

    static String requestHash(CreateBookingRequest r) {
        String canonical = r.hotelId() + "|" + r.roomTypeId() + "|" + r.checkIn() + "|" + r.checkOut() + "|" + r.rooms() + "|"
                + r.guestCount() + "|" + (r.paymentMethod() == null ? "" : r.paymentMethod().trim().toUpperCase());
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(canonical.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException(ex);
        }
    }
}
