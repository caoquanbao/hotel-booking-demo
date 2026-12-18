package com.hotelbooking.booking.inventory;

import com.hotelbooking.booking.catalog.Hotel;
import com.hotelbooking.booking.catalog.HotelRepository;
import com.hotelbooking.booking.catalog.RoomType;
import com.hotelbooking.booking.catalog.RoomTypeRepository;
import com.hotelbooking.booking.inventory.PartnerInventoryDtos.Item;
import com.hotelbooking.booking.inventory.PartnerInventoryDtos.SyncRequest;
import com.hotelbooking.common.web.ApiException;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Applies a partner inventory push to the authoritative inventory. The whole request is atomic: every affected row is
 * locked, a total below the rooms already reserved rejects the request (nothing is changed), otherwise all days are
 * upserted. Duplicate request ids are acknowledged without reprocessing.
 */
@Service
@RequiredArgsConstructor
public class PartnerInventorySyncService {

    static final int MAX_RANGE_DAYS = 90;

    public enum Outcome { APPLIED, DUPLICATE }

    /** Thrown when the push would oversell; carries what the alert needs (sent after the rollback). */
    public static class OversellException extends ApiException {
        private final transient Map<String, Object> alert;

        OversellException(Map<String, Object> alert) {
            super(HttpStatus.CONFLICT, "INVENTORY_BELOW_RESERVED", "Cannot reduce inventory below rooms already reserved");
            this.alert = alert;
        }

        public Map<String, Object> alert() {
            return alert;
        }
    }

    private final HotelRepository hotels;
    private final RoomTypeRepository roomTypes;
    private final InventoryRepository inventory;
    private final JdbcTemplate jdbc;

    public Hotel resolveHotel(String hotelCode) {
        return hotels.findByExternalCode(hotelCode)
                .orElseThrow(() -> new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "UNKNOWN_HOTEL", "hotel_id does not exist: " + hotelCode));
    }

    @Transactional
    public Outcome apply(Hotel hotel, SyncRequest request) {
        int inserted = jdbc.update("INSERT IGNORE INTO inventory_sync_requests (request_id, hotel_id, status) VALUES (?, ?, 'APPLIED')",
                request.requestId(), hotel.getId());
        if (inserted == 0) {
            return Outcome.DUPLICATE;
        }
        Map<String, RoomType> byCode = new java.util.HashMap<>();
        List<ValidatedItem> items = new ArrayList<>();
        for (Item item : request.inventories()) {
            RoomType roomType = byCode.computeIfAbsent(item.roomTypeId(), code -> roomTypes.findByHotelIdAndExternalCode(hotel.getId(), code)
                    .orElseThrow(() -> new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "UNKNOWN_ROOM_TYPE",
                            "room_type_id does not belong to hotel: " + code)));
            items.add(validate(roomType, item));
        }
        for (ValidatedItem v : items) {
            Map<LocalDate, InventoryRepository.DayRow> current = inventory.lockRange(v.roomType.getId(), v.start, v.end).stream()
                    .collect(Collectors.toMap(InventoryRepository.DayRow::date, Function.identity()));
            for (LocalDate d = v.start; !d.isAfter(v.end); d = d.plusDays(1)) {
                InventoryRepository.DayRow row = current.get(d);
                if (row != null && v.item.totalInventory() < row.reservedRooms()) {
                    throw new OversellException(Map.of(
                            "hotelId", hotel.getExternalCode(),
                            "roomTypeId", v.item.roomTypeId(),
                            "date", d.toString(),
                            "availableRooms", v.item.totalInventory(),
                            "requestedRooms", row.reservedRooms(),
                            "message", "Inventory update would oversell existing reserved rooms",
                            "requestId", request.requestId()));
                }
            }
        }
        for (ValidatedItem v : items) {
            PartnerInventoryDtos.Restrictions r = v.item.restrictions();
            for (LocalDate d = v.start; !d.isAfter(v.end); d = d.plusDays(1)) {
                inventory.upsertDay(v.roomType.getId(), d, v.item.totalInventory(), v.status,
                        r == null ? null : r.minStay(), r == null ? null : r.maxStay(),
                        r != null && Boolean.TRUE.equals(r.closedToArrival()),
                        r != null && Boolean.TRUE.equals(r.closedToDeparture()));
            }
        }
        return Outcome.APPLIED;
    }

    private record ValidatedItem(RoomType roomType, Item item, LocalDate start, LocalDate end, String status) {
    }

    private ValidatedItem validate(RoomType roomType, Item item) {
        LocalDate start = item.dateRange().start();
        LocalDate end = item.dateRange().end();
        if (start.isAfter(end)) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "INVALID_DATE_RANGE", "start date must be <= end date");
        }
        if (ChronoUnit.DAYS.between(start, end) + 1 > MAX_RANGE_DAYS) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "INVALID_DATE_RANGE", "date_range cannot exceed " + MAX_RANGE_DAYS + " days");
        }
        PartnerInventoryDtos.Restrictions r = item.restrictions();
        if (r != null && r.minStay() != null && r.maxStay() != null && r.minStay() > r.maxStay()) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "INVALID_RESTRICTIONS", "min_stay must be <= max_stay");
        }
        String status = switch (item.status().trim().toUpperCase(Locale.ROOT)) {
            case "OPEN", "AVAILABLE" -> "OPEN";
            case "CLOSED", "STOP_SELL" -> "CLOSED";
            default -> throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "INVALID_STATUS", "status must be OPEN or CLOSED");
        };
        return new ValidatedItem(roomType, item, start, end, status);
    }
}
