package com.hotelbooking.renter.catalog;

import com.hotelbooking.common.security.CurrentUser;
import com.hotelbooking.common.web.ApiException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Component;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

/** Read model of Booking's hotel catalogue (owner, location, rating), maintained from catalog events. */
@Component
public class Hotels {

    public record Hotel(long hotelId, String externalCode, Long ownerUserId, String name, String location,
                        double rating, int reviewCount) {
    }

    private static final RowMapper<Hotel> MAPPER = (rs, i) -> new Hotel(rs.getLong("hotel_id"), rs.getString("external_code"),
            (Long) rs.getObject("owner_user_id", Long.class), rs.getString("name"), rs.getString("location"),
            rs.getDouble("rating"), rs.getInt("review_count"));

    private final JdbcTemplate jdbc;

    public Hotels(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public void upsert(long hotelId, String externalCode, Long ownerUserId, String name, String location) {
        jdbc.update("""
                INSERT INTO hotels (hotel_id, external_code, owner_user_id, name, location, updated_at)
                VALUES (?, ?, ?, ?, ?, ?) AS new
                ON DUPLICATE KEY UPDATE external_code = new.external_code, owner_user_id = new.owner_user_id,
                                        name = new.name, location = new.location, updated_at = new.updated_at""",
                hotelId, externalCode, ownerUserId, name, location, Timestamp.from(Instant.now()));
    }

    /** Rating updates may arrive before the hotel itself; the row is created with a placeholder name. */
    public void updateRating(long hotelId, double rating, int reviewCount) {
        jdbc.update("""
                INSERT INTO hotels (hotel_id, name, rating, review_count, updated_at)
                VALUES (?, ?, ?, ?, ?) AS new
                ON DUPLICATE KEY UPDATE
                    rating = IF(new.review_count >= hotels.review_count, new.rating, hotels.rating),
                    review_count = GREATEST(hotels.review_count, new.review_count)""",
                hotelId, "Hotel-" + hotelId, rating, reviewCount, Timestamp.from(Instant.now()));
    }

    public Optional<Hotel> find(long hotelId) {
        List<Hotel> rows = jdbc.query("SELECT * FROM hotels WHERE hotel_id = ?", MAPPER, hotelId);
        return rows.stream().findFirst();
    }

    /** Loads the hotel and checks that the caller owns it (ADMIN may act on any hotel). */
    public Hotel requireOwned(long hotelId) {
        Hotel hotel = find(hotelId).orElseThrow(() -> ApiException.notFound("HOTEL_NOT_FOUND", "Hotel not found"));
        requireOwner(hotel.ownerUserId());
        return hotel;
    }

    public static void requireOwner(Long ownerUserId) {
        if (CurrentUser.hasRole("ADMIN")) {
            return;
        }
        if (ownerUserId == null || ownerUserId != CurrentUser.id()) {
            throw ApiException.forbidden("NOT_HOTEL_OWNER", "You do not own this hotel");
        }
    }
}
