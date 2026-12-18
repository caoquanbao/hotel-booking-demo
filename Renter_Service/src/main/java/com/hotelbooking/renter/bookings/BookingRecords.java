package com.hotelbooking.renter.bookings;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.sql.Date;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;

/**
 * Read model of bookings that matter to partners (confirmed, cancelled after confirmation, completed). Events can be
 * redelivered or arrive out of order, so a status only moves forward: CONFIRMED &lt; CANCELLED/REFUND_PENDING &lt; COMPLETED.
 */
@Component
public class BookingRecords {

    public record Record(long bookingId, long hotelId, long userId, LocalDate checkIn, LocalDate checkOut, String currency,
                         BigDecimal finalPrice, BigDecimal commissionAmount, BigDecimal hotelPayout, String status,
                         Instant completedAt) {
    }

    private final JdbcTemplate jdbc;

    public BookingRecords(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public void upsert(Record r) {
        jdbc.update("""
                INSERT INTO booking_records (booking_id, hotel_id, user_id, check_in, check_out, currency, final_price,
                                             commission_amount, hotel_payout, status, completed_at, updated_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?) AS new
                ON DUPLICATE KEY UPDATE
                    completed_at = IF(%1$s >= %2$s, COALESCE(new.completed_at, booking_records.completed_at), booking_records.completed_at),
                    updated_at   = IF(%1$s >= %2$s, new.updated_at, booking_records.updated_at),
                    status       = IF(%1$s >= %2$s, new.status, booking_records.status)""".formatted(
                        rank("new.status"), rank("booking_records.status")),
                r.bookingId(), r.hotelId(), r.userId(), Date.valueOf(r.checkIn()), Date.valueOf(r.checkOut()), r.currency(),
                r.finalPrice(), r.commissionAmount(), r.hotelPayout(), r.status(),
                r.completedAt() == null ? null : Timestamp.from(r.completedAt()), Timestamp.from(Instant.now()));
    }

    private static String rank(String column) {
        return "(CASE " + column + " WHEN 'CONFIRMED' THEN 1 WHEN 'CANCELLED' THEN 2 WHEN 'REFUND_PENDING' THEN 2"
                + " WHEN 'COMPLETED' THEN 3 ELSE 0 END)";
    }
}
