package com.hotelbooking.booking.booking;

import com.hotelbooking.booking.booking.BookingDtos.CreateBookingRequest;
import com.hotelbooking.booking.catalog.RoomType;
import com.hotelbooking.booking.catalog.RoomTypeRepository;
import com.hotelbooking.booking.config.BookingProperties;
import com.hotelbooking.booking.inventory.InventoryService;
import com.hotelbooking.booking.payment.Payment;
import com.hotelbooking.booking.payment.PaymentProvider;
import com.hotelbooking.booking.payment.PaymentRepository;
import com.hotelbooking.booking.payment.PaymentStatus;
import com.hotelbooking.booking.pricing.PricingResult;
import com.hotelbooking.booking.pricing.PricingService;
import com.hotelbooking.booking.refund.RefundPolicy;
import com.hotelbooking.booking.refund.RefundService;
import com.hotelbooking.booking.review.ReviewerProfiles;
import com.hotelbooking.common.web.ApiException;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.HexFormat;

/**
 * Transactional booking commands. Each public method is one local transaction that changes booking state, inventory,
 * payment state and writes the matching outbox events together.
 */
@Service
@RequiredArgsConstructor
public class BookingCommandService {

    private final BookingRepository bookings;
    private final PaymentRepository payments;
    private final RoomTypeRepository roomTypes;
    private final InventoryService inventory;
    private final PricingService pricing;
    private final BookingEvents events;
    private final ReviewerProfiles reviewerProfiles;
    private final BookingProperties properties;
    private final RefundService refunds;

    public record Created(Booking booking, Payment payment) {
    }

    @Transactional
    public Created create(CreateBookingRequest req, long userId, String email, String idempotencyKey, String requestHash) {
        RoomType roomType = roomTypes.findByIdAndHotelId(req.roomTypeId(), req.hotelId())
                .orElseThrow(() -> ApiException.notFound("ROOM_TYPE_NOT_FOUND", "Room type " + req.roomTypeId() + " does not belong to hotel " + req.hotelId()));
        PaymentProvider provider = PaymentProvider.parse(req.paymentMethod());
        int nights = (int) ChronoUnit.DAYS.between(req.checkIn(), req.checkOut());

        inventory.reserveAllNights(roomType.getId(), req.checkIn(), req.checkOut(), req.rooms());

        long base = roomType.getBasePricePerNight()
                .multiply(BigDecimal.valueOf(nights))
                .multiply(BigDecimal.valueOf(req.rooms()))
                .setScale(0, RoundingMode.HALF_UP)
                .longValueExact();
        PricingResult price = pricing.calculatePrice(base);

        Instant now = Instant.now();
        Booking b = new Booking();
        b.setUserId(userId);
        b.setHotelId(req.hotelId());
        b.setRoomTypeId(roomType.getId());
        b.setCheckIn(req.checkIn());
        b.setCheckOut(req.checkOut());
        b.setNights(nights);
        b.setRooms(req.rooms());
        b.setGuestCount(req.guestCount());
        b.setBasePrice(BigDecimal.valueOf(price.basePrice()));
        b.setPromotionDiscount(BigDecimal.valueOf(price.promotionDiscount()));
        b.setTierDiscount(BigDecimal.valueOf(price.tierDiscount()));
        b.setFinalPrice(BigDecimal.valueOf(price.finalPrice()));
        b.setCommissionAmount(BigDecimal.valueOf(price.commissionAmount()));
        b.setHotelPayout(BigDecimal.valueOf(price.hotelPayout()));
        b.setStatus(BookingStatus.PENDING_PAYMENT);
        b.setIdempotencyKey(idempotencyKey);
        b.setRequestHash(requestHash);
        b.setCustomerEmail(email);
        b.setHoldExpiresAt(now.plus(properties.getHoldTtl()));
        bookings.saveAndFlush(b); // unique (user_id, idempotency_key) is checked here

        Payment p = new Payment();
        p.setBookingId(b.getId());
        p.setProvider(provider);
        p.setOrderId(provider.name() + "-" + b.getId() + "-" + HexFormat.of().formatHex(randomBytes()));
        p.setAmount(b.getFinalPrice());
        p.setStatus(PaymentStatus.PENDING);
        payments.saveAndFlush(p);

        reviewerProfiles.ensure(userId, email);
        events.created(b);
        return new Created(b, p);
    }

    /**
     * Customer cancellation. PENDING_PAYMENT can always be cancelled (nothing was paid). CONFIRMED can be cancelled until
     * the check-out date; the refund follows the configured refund policy (RefundPolicy, demo default: >= 48h before
     * check-in 100 %, 24-48h 50 %, less or after check-in 0 %). The conditional transition guarantees a single inventory
     * release and a single refund decision even under concurrent requests. A cancelled booking never reaches COMPLETED,
     * so it never produces a payout line; any retained amount stays with the platform (ADR-0011).
     */
    @Transactional
    public BookingDtos.CancelBookingResponse cancel(long bookingId, long userId) {
        Booking b = bookings.findById(bookingId).filter(x -> x.getUserId() == userId)
                .orElseThrow(() -> ApiException.notFound("BOOKING_NOT_FOUND", "Booking not found"));
        BookingStatus previous = b.getStatus();
        Instant now = Instant.now();
        LocalDate today = LocalDate.ofInstant(now, properties.getZone());
        if (previous == BookingStatus.CONFIRMED && !today.isBefore(b.getCheckOut())) {
            throw ApiException.conflict("CANCELLATION_WINDOW_CLOSED", "The stay has ended; the booking can no longer be cancelled");
        }
        if (previous != BookingStatus.PENDING_PAYMENT && previous != BookingStatus.CONFIRMED) {
            throw ApiException.conflict("BOOKING_NOT_CANCELLABLE", "Booking cannot be cancelled in status " + previous);
        }
        if (bookings.cancel(bookingId, userId, previous, now) != 1) {
            throw ApiException.conflict("BOOKING_NOT_CANCELLABLE", "Booking status changed concurrently, reload and retry");
        }
        inventory.releaseAllNights(b.getRoomTypeId(), b.getCheckIn(), b.getCheckOut(), b.getRooms());
        RefundPolicy.Decision refund = null;
        Payment payment = payments.findByBookingId(bookingId).orElseThrow(); // context was cleared by the transition: fresh read
        if (previous == BookingStatus.PENDING_PAYMENT) {
            payments.transition(payment.getId(), PaymentStatus.PENDING, PaymentStatus.CANCELLED, "booking cancelled by customer");
        } else {
            refund = refunds.onCancellation(payment, b, now);
            reviewerProfiles.increment(userId, ReviewerProfiles.Counter.CANCELLED_BOOKINGS);
        }
        b.setStatus(BookingStatus.CANCELLED);
        boolean refundRequired = refund != null && refund.refundable();
        events.cancelled(b, previous, refundRequired, "Cancelled by user");
        return new BookingDtos.CancelBookingResponse(bookingId, BookingStatus.CANCELLED.name(), true, refundRequired,
                refund == null ? null : refund.percent(),
                refund == null ? null : refund.refund(),
                refund == null ? null : refund.retained(),
                refund == null ? null : refund.rule());
    }

    /** Expires one hold if it is still pending and past its deadline. Returns false when another actor won the race. */
    @Transactional
    public boolean expire(long bookingId) {
        Instant now = Instant.now();
        Booking b = bookings.lockById(bookingId).orElse(null);
        if (b == null || bookings.expire(bookingId, now) != 1) {
            return false;
        }
        inventory.releaseAllNights(b.getRoomTypeId(), b.getCheckIn(), b.getCheckOut(), b.getRooms());
        payments.findByBookingId(bookingId).ifPresent(p ->
                payments.transition(p.getId(), PaymentStatus.PENDING, PaymentStatus.EXPIRED, "payment window expired"));
        b.setStatus(BookingStatus.EXPIRED);
        events.expired(b);
        return true;
    }

    /** Marks a finished stay COMPLETED (payout eligible). */
    @Transactional
    public boolean complete(long bookingId) {
        LocalDate today = LocalDate.now(properties.getZone());
        Instant now = Instant.now();
        Booking b = bookings.lockById(bookingId).orElse(null);
        if (b == null || bookings.complete(bookingId, today, now) != 1) {
            return false;
        }
        b.setStatus(BookingStatus.COMPLETED);
        b.setCompletedAt(now);
        reviewerProfiles.increment(b.getUserId(), ReviewerProfiles.Counter.VERIFIED_STAYS);
        events.completed(b);
        return true;
    }

    private static final java.security.SecureRandom RANDOM = new java.security.SecureRandom();

    private static byte[] randomBytes() {
        byte[] bytes = new byte[6];
        RANDOM.nextBytes(bytes);
        return bytes;
    }

    static void requireValidStay(CreateBookingRequest req, BookingProperties properties) {
        LocalDate today = LocalDate.now(properties.getZone());
        if (!req.checkOut().isAfter(req.checkIn())) {
            throw ApiException.badRequest("INVALID_DATES", "checkOut must be after checkIn");
        }
        if (req.checkIn().isBefore(today)) {
            throw ApiException.badRequest("INVALID_DATES", "checkIn cannot be in the past");
        }
        if (req.checkIn().isAfter(today.plusDays(properties.getMaxAdvanceDays()))) {
            throw ApiException.badRequest("INVALID_DATES", "checkIn is too far in the future");
        }
        long nights = ChronoUnit.DAYS.between(req.checkIn(), req.checkOut());
        if (nights > properties.getMaxNights()) {
            throw ApiException.badRequest("INVALID_DATES", "A booking can cover at most " + properties.getMaxNights() + " nights");
        }
        if (req.rooms() > properties.getMaxRoomsPerBooking()) {
            throw ApiException.badRequest("TOO_MANY_ROOMS", "At most " + properties.getMaxRoomsPerBooking() + " rooms per booking");
        }
    }
}
