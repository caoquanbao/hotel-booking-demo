package com.hotelbooking.booking.booking;

import com.hotelbooking.common.security.CurrentUser;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@Tag(name = "Customer bookings")
@RestController
@RequestMapping("/api/customer/bookings")
@RequiredArgsConstructor
public class BookingController {

    private final BookingFacade facade;
    private final BookingCommandService commands;
    private final BookingRepository bookings;

    @Operation(summary = "Create a booking (holds the rooms until payment or expiry). Supports Idempotency-Key")
    @PostMapping
    public ResponseEntity<BookingDtos.CreateBookingResponse> create(@Valid @RequestBody BookingDtos.CreateBookingRequest request,
                                                                    @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
                                                                    HttpServletRequest http) {
        var response = facade.create(request, CurrentUser.id(), CurrentUser.email(), idempotencyKey, http.getRemoteAddr());
        return ResponseEntity.status(HttpStatus.OK).body(response);
    }

    @Operation(summary = "Get a fresh payment URL for a booking that is still awaiting payment")
    @PostMapping("/{id}/payment-session")
    public BookingDtos.PaymentSessionResponse paymentSession(@PathVariable("id") long id, HttpServletRequest http) {
        return facade.paymentSession(id, CurrentUser.id(), http.getRemoteAddr());
    }

    @Operation(summary = "Cancel one of my bookings")
    @PostMapping("/{id}/cancel")
    public BookingDtos.ApiSuccessResponse<BookingDtos.CancelBookingResponse> cancel(@PathVariable("id") long id) {
        return new BookingDtos.ApiSuccessResponse<>(true, "Booking cancelled successfully", commands.cancel(id, CurrentUser.id()));
    }

    @Operation(summary = "List my bookings, newest first")
    @GetMapping
    public List<BookingDtos.CustomerBookingSummary> listMine() {
        return bookings.findByUserIdOrderByCreatedAtDesc(CurrentUser.id()).stream()
                .map(b -> new BookingDtos.CustomerBookingSummary(b.getId(), b.getHotelId(), b.getRoomTypeId(), b.getCheckIn(),
                        b.getCheckOut(), b.getRooms(), b.getGuestCount(), b.getStatus().name(), b.getFinalPrice(), b.getCurrency(),
                        b.getHoldExpiresAt(), b.getCreatedAt()))
                .toList();
    }
}
