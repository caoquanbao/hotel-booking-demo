package com.hotelbooking.booking.review;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

/**
 * Local read model of users for trust scoring. Rows are created by {@code auth.user.registered} or lazily on first use;
 * counters change only through atomic increments.
 */
@Repository
@RequiredArgsConstructor
public class ReviewerProfiles {

    public record Profile(long userId, Instant accountCreatedAt, int totalBookings, int cancelledBookings, int verifiedStays,
                          int reviewCount, int helpfulVotesReceived, double ipReputationScore) {
        public double cancelRate() {
            return totalBookings == 0 ? 0d : Math.min(1d, (double) cancelledBookings / totalBookings);
        }
    }

    private final JdbcTemplate jdbc;

    /** Creates the profile if missing. An earlier registration time (from Auth) always wins over a lazy "now". */
    public void upsertRegistered(long userId, String email, Instant registeredAt) {
        jdbc.update("""
                INSERT INTO reviewer_profiles (user_id, email, account_created_at) VALUES (?, ?, ?) AS new
                ON DUPLICATE KEY UPDATE email = COALESCE(new.email, reviewer_profiles.email),
                    account_created_at = LEAST(reviewer_profiles.account_created_at, new.account_created_at)""",
                userId, email, Timestamp.from(registeredAt));
    }

    public void ensure(long userId, String email) {
        jdbc.update("INSERT IGNORE INTO reviewer_profiles (user_id, email, account_created_at) VALUES (?, ?, NOW(3))", userId, email);
    }

    public void increment(long userId, Counter counter) {
        ensure(userId, null);
        jdbc.update("UPDATE reviewer_profiles SET " + counter.column + " = " + counter.column + " + 1 WHERE user_id = ?", userId);
    }

    public Optional<Profile> find(long userId) {
        List<Profile> rows = jdbc.query("""
                SELECT user_id, account_created_at, total_bookings, cancelled_bookings, verified_stays, review_count,
                       helpful_votes_received, ip_reputation_score
                  FROM reviewer_profiles WHERE user_id = ?""",
                (rs, i) -> new Profile(rs.getLong(1), rs.getTimestamp(2).toInstant(), rs.getInt(3), rs.getInt(4), rs.getInt(5),
                        rs.getInt(6), rs.getInt(7), rs.getDouble(8)), userId);
        return rows.stream().findFirst();
    }

    public enum Counter {
        TOTAL_BOOKINGS("total_bookings"), CANCELLED_BOOKINGS("cancelled_bookings"), VERIFIED_STAYS("verified_stays"),
        REVIEW_COUNT("review_count");

        private final String column;

        Counter(String column) {
            this.column = column;
        }
    }
}
