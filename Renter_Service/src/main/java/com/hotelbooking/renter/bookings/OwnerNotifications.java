package com.hotelbooking.renter.bookings;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;

/** In-app notifications for hotel owners (one per paid booking). */
@Component
public class OwnerNotifications {

    static final String BOOKING_PAID_MESSAGE = "You have a new booking. Payment completed.";

    public record OwnerNotification(long id, long hotelId, long bookingId, String message, Instant createdAt, boolean isRead) {
    }

    private final JdbcTemplate jdbc;

    public OwnerNotifications(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public void bookingPaid(long hotelId, long bookingId) {
        jdbc.update("INSERT IGNORE INTO owner_notifications (hotel_id, booking_id, message, created_at) VALUES (?, ?, ?, ?)",
                hotelId, bookingId, BOOKING_PAID_MESSAGE, Timestamp.from(Instant.now()));
    }

    public List<OwnerNotification> forHotel(long hotelId, int limit) {
        return jdbc.query("""
                SELECT id, hotel_id, booking_id, message, created_at, is_read FROM owner_notifications
                WHERE hotel_id = ? ORDER BY created_at DESC, id DESC LIMIT ?""",
                (rs, i) -> new OwnerNotification(rs.getLong(1), rs.getLong(2), rs.getLong(3), rs.getString(4),
                        rs.getTimestamp(5).toInstant(), rs.getBoolean(6)), hotelId, limit);
    }

    public int markRead(long hotelId, long notificationId) {
        return jdbc.update("UPDATE owner_notifications SET is_read = TRUE WHERE id = ? AND hotel_id = ?", notificationId, hotelId);
    }
}
