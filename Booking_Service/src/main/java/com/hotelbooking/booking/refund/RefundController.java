package com.hotelbooking.booking.refund;

import com.hotelbooking.booking.booking.BookingRepository;
import com.hotelbooking.common.security.CurrentUser;
import com.hotelbooking.common.web.ApiException;
import io.swagger.v3.oas.annotations.Operation;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Set;

@RestController
public class RefundController {

    private static final Set<String> STATUSES = Set.of("PENDING", "NOT_REFUNDABLE");

    private final RefundLedger ledger;
    private final BookingRepository bookings;

    public RefundController(RefundLedger ledger, BookingRepository bookings) {
        this.ledger = ledger;
        this.bookings = bookings;
    }

    @Operation(summary = "Refund decision for one of my bookings (404 when there is none)")
    @GetMapping("/api/customer/bookings/{id}/refund")
    public RefundLedger.RefundView mine(@PathVariable("id") long id) {
        long userId = CurrentUser.id();
        bookings.findById(id).filter(b -> b.getUserId() == userId)
                .orElseThrow(() -> ApiException.notFound("BOOKING_NOT_FOUND", "Booking not found"));
        return ledger.forBooking(id).orElseThrow(() -> ApiException.notFound("REFUND_NOT_FOUND", "No refund for this booking"));
    }

    @Operation(summary = "Refund audit trail for operators (ADMIN)")
    @GetMapping("/api/admin/refunds")
    public List<RefundLedger.RefundView> list(@RequestParam(name = "status", defaultValue = "PENDING") String status,
                                              @RequestParam(name = "limit", defaultValue = "50") int limit) {
        if (!STATUSES.contains(status)) {
            throw ApiException.badRequest("INVALID_STATUS", "status must be one of " + STATUSES);
        }
        return ledger.byStatus(status, Math.max(1, Math.min(limit, 200)));
    }
}
