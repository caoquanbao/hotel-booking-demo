package com.hotelbooking.booking.search;

import com.hotelbooking.booking.config.BookingProperties;
import com.hotelbooking.booking.search.SearchDtos.SearchRequest;
import com.hotelbooking.booking.search.SearchDtos.SearchResult;
import com.hotelbooking.common.web.ApiException;
import io.micrometer.core.annotation.Timed;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.sql.Date;
import java.time.temporal.ChronoUnit;
import java.util.Comparator;
import java.util.List;

/**
 * Hotel search with organic ranking. One aggregate SQL statement returns every candidate (hotel x room type) with its
 * availability over the stay, the hotel rating and its successful-booking count; ranking and paging happen in memory.
 * (The original implementation issued 1 + H + 3R queries, AUDIT BUS-15.)
 * <p>
 * A room type is available only if every night has an OPEN inventory row with enough free rooms and the arrival /
 * departure restrictions allow the stay, i.e. exactly the rule booking creation enforces.
 */
@Service
@RequiredArgsConstructor
public class SearchService {

    private static final int DEFAULT_SIZE = 50;

    private final NamedParameterJdbcTemplate jdbc;
    private final OrganicRanking ranking;
    private final BookingProperties properties;

    private record Candidate(SearchResult result, double score) {
    }

    @Timed(value = "booking.search", histogram = true)
    public List<SearchResult> search(SearchRequest req) {
        if (!req.checkOut().isAfter(req.checkIn())) {
            throw ApiException.badRequest("INVALID_DATES", "checkOut must be after checkIn");
        }
        long nights = ChronoUnit.DAYS.between(req.checkIn(), req.checkOut());
        if (nights > properties.getMaxNights()) {
            throw ApiException.badRequest("INVALID_DATES", "Stay too long");
        }
        int rooms = req.rooms() == null ? 1 : req.rooms();
        String location = req.location() == null || req.location().isBlank() ? null : "%" + escapeLike(req.location().trim()) + "%";

        MapSqlParameterSource params = new MapSqlParameterSource()
                .addValue("checkIn", Date.valueOf(req.checkIn()))
                .addValue("checkOut", Date.valueOf(req.checkOut()))
                .addValue("location", location);
        double budget = req.userBudget() == null ? 0d : req.userBudget();

        // LATERAL derived tables aggregate inventory and bookings only for the room types/hotels that match the location,
        // using the (room_type_id, stay_date) and (hotel_id, status) indexes. The earlier GROUP BY over the whole
        // date range scanned every inventory row of every hotel on each search (see BENCHMARK.md). One range read over
        // [checkIn, checkOut] per room type yields the nights, the arrival restrictions (checkIn row) and the departure
        // closure (checkOut row); separate point lookups for arrival/departure cost two more index probes per room type.
        List<Candidate> candidates = jdbc.query("""
                SELECT h.id AS hotel_id, h.name AS hotel_name, h.location, h.latitude, h.longitude,
                       rt.id AS room_type_id, rt.name AS room_type_name, rt.base_price_per_night,
                       COALESCE(inv.open_nights, 0) AS open_nights, inv.min_free,
                       inv.closed_to_arrival, inv.min_stay, inv.max_stay, inv.closed_to_departure,
                       COALESCE(hrs.rating, 0) AS rating, COALESCE(bc.booking_count, 0) AS booking_count
                  FROM hotels h
                  JOIN room_types rt ON rt.hotel_id = h.id
                  LEFT JOIN LATERAL (SELECT SUM(ri.stay_date < :checkOut AND ri.status = 'OPEN') AS open_nights,
                                            MIN(CASE WHEN ri.stay_date < :checkOut THEN ri.total_rooms - ri.reserved_rooms END) AS min_free,
                                            MAX(CASE WHEN ri.stay_date = :checkIn THEN ri.closed_to_arrival END) AS closed_to_arrival,
                                            MAX(CASE WHEN ri.stay_date = :checkIn THEN ri.min_stay END) AS min_stay,
                                            MAX(CASE WHEN ri.stay_date = :checkIn THEN ri.max_stay END) AS max_stay,
                                            MAX(CASE WHEN ri.stay_date = :checkOut THEN ri.closed_to_departure END) AS closed_to_departure
                                       FROM room_inventory ri
                                      WHERE ri.room_type_id = rt.id AND ri.stay_date >= :checkIn AND ri.stay_date <= :checkOut) inv ON TRUE
                  LEFT JOIN hotel_rating_summary hrs ON hrs.hotel_id = h.id
                  LEFT JOIN LATERAL (SELECT COUNT(*) AS booking_count FROM bookings b
                                      WHERE b.hotel_id = h.id AND b.status IN ('CONFIRMED', 'COMPLETED')) bc ON TRUE
                 WHERE (:location IS NULL OR h.location LIKE :location)""",
                params, (rs, i) -> {
                    int openNights = rs.getInt("open_nights");
                    Integer minFree = nullableInt(rs.getObject("min_free"));
                    Integer minStay = nullableInt(rs.getObject("min_stay"));
                    Integer maxStay = nullableInt(rs.getObject("max_stay"));
                    boolean available = openNights == nights && minFree != null && minFree >= rooms
                            && !rs.getBoolean("closed_to_arrival") && !rs.getBoolean("closed_to_departure")
                            && (minStay == null || nights >= minStay) && (maxStay == null || nights <= maxStay);
                    BigDecimal estimated = rs.getBigDecimal("base_price_per_night")
                            .multiply(BigDecimal.valueOf(nights)).multiply(BigDecimal.valueOf(rooms));
                    double distance = distanceKm(req, rs.getBigDecimal("latitude"), rs.getBigDecimal("longitude"));
                    double score = ranking.score(rs.getDouble("rating"), rs.getInt("booking_count"), distance, estimated.doubleValue(), budget);
                    SearchResult result = new SearchResult(rs.getLong("hotel_id"), rs.getString("hotel_name"), rs.getString("location"),
                            rs.getLong("room_type_id"), rs.getString("room_type_name"), rooms, available, estimated,
                            req.checkIn(), req.checkOut());
                    return new Candidate(result, score);
                });

        int size = req.size() == null ? DEFAULT_SIZE : req.size();
        int page = req.page() == null ? 0 : req.page();
        return candidates.stream()
                .sorted(Comparator.comparingDouble(Candidate::score).reversed()
                        .thenComparing(c -> c.result().hotelId())
                        .thenComparing(c -> c.result().roomTypeId()))
                .skip((long) page * size)
                .limit(size)
                .map(Candidate::result)
                .toList();
    }

    /** Haversine distance; 0 (neutral, as before) when either side has no coordinates. */
    static double distanceKm(SearchRequest req, BigDecimal lat, BigDecimal lng) {
        if (req.userSearchLat() == null || req.userSearchLng() == null || lat == null || lng == null) {
            return 0d;
        }
        double dLat = Math.toRadians(lat.doubleValue() - req.userSearchLat());
        double dLng = Math.toRadians(lng.doubleValue() - req.userSearchLng());
        double a = Math.sin(dLat / 2) * Math.sin(dLat / 2) + Math.cos(Math.toRadians(req.userSearchLat()))
                * Math.cos(Math.toRadians(lat.doubleValue())) * Math.sin(dLng / 2) * Math.sin(dLng / 2);
        return 6371d * 2 * Math.atan2(Math.sqrt(a), Math.sqrt(1 - a));
    }

    private static Integer nullableInt(Object value) {
        return value == null ? null : ((Number) value).intValue();
    }

    private static String escapeLike(String s) {
        return s.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
    }
}
