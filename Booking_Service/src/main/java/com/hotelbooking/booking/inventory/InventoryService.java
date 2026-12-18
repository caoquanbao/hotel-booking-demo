package com.hotelbooking.booking.inventory;

import com.hotelbooking.common.web.ApiException;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.temporal.ChronoUnit;

/**
 * Reservation and release of room-nights. Must run inside the caller's transaction so that the inventory change and
 * the booking state change commit or roll back together.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class InventoryService {

    private final InventoryRepository repository;
    private final MeterRegistry meterRegistry;

    /**
     * Reserves {@code rooms} on every night of the stay or throws (invariant 2: all nights or none; the caller's
     * transaction rolls back any partial update).
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void reserveAllNights(long roomTypeId, LocalDate checkIn, LocalDate checkOut, int rooms) {
        int nights = (int) ChronoUnit.DAYS.between(checkIn, checkOut);
        checkRestrictions(roomTypeId, checkIn, checkOut, nights);
        int updated = repository.reserve(roomTypeId, checkIn, checkOut, rooms);
        if (updated != nights) {
            meterRegistry.counter("booking.inventory.rejected").increment();
            throw new ApiException(HttpStatus.CONFLICT, "INSUFFICIENT_INVENTORY",
                    "Not enough rooms for every night of the selected stay");
        }
    }

    /**
     * Releases a previous reservation. Callers only invoke this after a successful conditional state transition out of
     * a holding state, so each booking is released at most once (invariant 3).
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void releaseAllNights(long roomTypeId, LocalDate checkIn, LocalDate checkOut, int rooms) {
        int nights = (int) ChronoUnit.DAYS.between(checkIn, checkOut);
        int updated = repository.release(roomTypeId, checkIn, checkOut, rooms);
        if (updated != nights) {
            meterRegistry.counter("booking.inventory.release_mismatch").increment();
            log.error("Inventory release mismatch roomType={} {}..{} rooms={} updated={} nights={}",
                    roomTypeId, checkIn, checkOut, rooms, updated, nights);
            throw new IllegalStateException("Inventory release mismatch for room type " + roomTypeId);
        }
    }

    private void checkRestrictions(long roomTypeId, LocalDate checkIn, LocalDate checkOut, int nights) {
        repository.restrictions(roomTypeId, checkIn).ifPresent(arrival -> {
            if (arrival.closedToArrival()) {
                throw restriction("Arrival is not allowed on " + checkIn);
            }
            if (arrival.minStay() != null && nights < arrival.minStay()) {
                throw restriction("Minimum stay for this arrival date is " + arrival.minStay() + " nights");
            }
            if (arrival.maxStay() != null && nights > arrival.maxStay()) {
                throw restriction("Maximum stay for this arrival date is " + arrival.maxStay() + " nights");
            }
        });
        repository.restrictions(roomTypeId, checkOut).ifPresent(departure -> {
            if (departure.closedToDeparture()) {
                throw restriction("Departure is not allowed on " + checkOut);
            }
        });
    }

    private static ApiException restriction(String message) {
        return new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "STAY_RESTRICTED", message);
    }
}
