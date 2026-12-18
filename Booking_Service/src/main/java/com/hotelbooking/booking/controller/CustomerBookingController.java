package com.hotelbooking.booking.controller;

import com.hotelbooking.booking.dto.ApiSuccessResponse;
import com.hotelbooking.booking.dto.CancelBookingResponse;
import com.hotelbooking.booking.dto.CreateBookingRequest;
import com.hotelbooking.booking.dto.CreateBookingResponse;
import com.hotelbooking.booking.dto.CustomerBookingSummary;
import com.hotelbooking.booking.service.BookingService;
import com.hotelbooking.booking.service.CurrentUserService;
import com.hotelbooking.booking.service.CustomerBookingQueryService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequiredArgsConstructor
@RequestMapping("/api/customer/bookings")
public class CustomerBookingController {

    private final BookingService bookingService;
    private final CustomerBookingQueryService bookingQueryService;
    private final CurrentUserService currentUserService;

    @PostMapping
    public ResponseEntity<CreateBookingResponse> create(@RequestBody CreateBookingRequest req,
                                                        @RequestHeader(value = "Idempotency-Key", required = false) String idemKey) {
        var result = bookingService.createBooking(req, currentUserService.getCurrentUserId(), idemKey);

        String paymentUrl = result.paymentSession() == null ? null : result.paymentSession().paymentUrl();

        return ResponseEntity.ok(
                CreateBookingResponse.builder()
                        .bookingId(result.booking().getId())
                        .status(result.booking().getStatus().name())
                        .totalAmount(result.booking().getTotalAmount())
                        .basePrice(toLong(result.booking().getBasePrice()))
                        .promotionDiscount(toLong(result.booking().getPromotionDiscount()))
                        .tierDiscount(toLong(result.booking().getTierDiscount()))
                        .finalPrice(toLong(result.booking().getFinalPrice()))
                        .commission(toLong(result.booking().getCommissionAmount()))
                        .hotelPayout(toLong(result.booking().getHotelPayout()))
                        .paymentUrl(paymentUrl)
                        .build()
        );
    }

    @PostMapping("/{id}/cancel")
    public ResponseEntity<ApiSuccessResponse<CancelBookingResponse>> cancel(@PathVariable("id") Long bookingId) {
        var result = bookingService.cancelBooking(bookingId, currentUserService.getCurrentUserId());
        return ResponseEntity.ok(new ApiSuccessResponse<>(
                true,
                "Booking cancelled successfully",
                new CancelBookingResponse(result.bookingId(), result.status().name(), result.inventoryRestored())
        ));
    }

    @GetMapping
    public ResponseEntity<List<CustomerBookingSummary>> listMine() {
        return ResponseEntity.ok(bookingQueryService.listMyBookings(currentUserService.getCurrentUserId()));
    }

    private Long toLong(java.math.BigDecimal value) {
        return value == null ? null : value.longValue();
    }
}
