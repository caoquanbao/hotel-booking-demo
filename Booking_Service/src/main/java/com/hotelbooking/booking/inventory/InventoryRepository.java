package com.hotelbooking.booking.inventory;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.sql.Date;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

/**
 * SQL for the authoritative inventory. Every mutation is a single conditional UPDATE so the database, not the
 * application, decides whether rooms are still free (no read-check-write races).
 */
@Repository
@RequiredArgsConstructor
public class InventoryRepository {

    private final JdbcTemplate jdbc;

    public record DayRestrictions(LocalDate date, String status, Integer minStay, Integer maxStay,
                                  boolean closedToArrival, boolean closedToDeparture) {
    }

    public record DayRow(LocalDate date, int totalRooms, int reservedRooms) {
    }

    /** Adds {@code rooms} to reserved_rooms on every night in [checkIn, checkOut) that is OPEN and has room. */
    public int reserve(long roomTypeId, LocalDate checkIn, LocalDate checkOut, int rooms) {
        return jdbc.update("""
                UPDATE room_inventory
                   SET reserved_rooms = reserved_rooms + ?
                 WHERE room_type_id = ? AND stay_date >= ? AND stay_date < ?
                   AND status = 'OPEN' AND total_rooms - reserved_rooms >= ?""",
                rooms, roomTypeId, Date.valueOf(checkIn), Date.valueOf(checkOut), rooms);
    }

    /** Removes {@code rooms} from reserved_rooms on every night of the stay (never below zero). */
    public int release(long roomTypeId, LocalDate checkIn, LocalDate checkOut, int rooms) {
        return jdbc.update("""
                UPDATE room_inventory
                   SET reserved_rooms = reserved_rooms - ?
                 WHERE room_type_id = ? AND stay_date >= ? AND stay_date < ? AND reserved_rooms >= ?""",
                rooms, roomTypeId, Date.valueOf(checkIn), Date.valueOf(checkOut), rooms);
    }

    public Optional<DayRestrictions> restrictions(long roomTypeId, LocalDate date) {
        List<DayRestrictions> rows = jdbc.query("""
                SELECT stay_date, status, min_stay, max_stay, closed_to_arrival, closed_to_departure
                  FROM room_inventory WHERE room_type_id = ? AND stay_date = ?""",
                (rs, i) -> new DayRestrictions(rs.getDate(1).toLocalDate(), rs.getString(2),
                        rs.getObject(3) == null ? null : ((Number) rs.getObject(3)).intValue(), rs.getObject(4) == null ? null : ((Number) rs.getObject(4)).intValue(), rs.getBoolean(5), rs.getBoolean(6)),
                roomTypeId, Date.valueOf(date));
        return rows.stream().findFirst();
    }

    /** Locks the rows of a date range (partner sync) and returns their counters. */
    public List<DayRow> lockRange(long roomTypeId, LocalDate from, LocalDate toInclusive) {
        return jdbc.query("""
                SELECT stay_date, total_rooms, reserved_rooms FROM room_inventory
                 WHERE room_type_id = ? AND stay_date BETWEEN ? AND ? FOR UPDATE""",
                (rs, i) -> new DayRow(rs.getDate(1).toLocalDate(), rs.getInt(2), rs.getInt(3)),
                roomTypeId, Date.valueOf(from), Date.valueOf(toInclusive));
    }

    public void upsertDay(long roomTypeId, LocalDate date, int totalRooms, String status, Integer minStay, Integer maxStay,
                          boolean closedToArrival, boolean closedToDeparture) {
        jdbc.update("""
                INSERT INTO room_inventory (room_type_id, stay_date, total_rooms, reserved_rooms, status, min_stay, max_stay,
                                            closed_to_arrival, closed_to_departure)
                VALUES (?, ?, ?, 0, ?, ?, ?, ?, ?) AS new
                ON DUPLICATE KEY UPDATE total_rooms = new.total_rooms, status = new.status,
                    min_stay = new.min_stay, max_stay = new.max_stay,
                    closed_to_arrival = new.closed_to_arrival, closed_to_departure = new.closed_to_departure""",
                roomTypeId, Date.valueOf(date), totalRooms, status, minStay, maxStay, closedToArrival, closedToDeparture);
    }
}
