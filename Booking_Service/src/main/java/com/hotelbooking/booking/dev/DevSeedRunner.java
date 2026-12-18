package com.hotelbooking.booking.dev;

import com.hotelbooking.booking.catalog.CatalogEvents;
import com.hotelbooking.booking.catalog.HotelRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import java.sql.Date;
import java.time.LocalDate;
import java.time.ZoneId;

/**
 * Demo catalogue for local development (profile dev + booking.dev-seed.enabled). Same hotels and room types as the
 * original seed; inventory is generated for the next 90 days so the demo never runs out of dates. Owner ids match the
 * Auth dev seed (owner@test.com = 5 owns hotels 1 and 2, owner2@test.com = 6 owns hotel 3). Idempotent.
 */
@Slf4j
@Component
@Profile("dev")
@ConditionalOnProperty(prefix = "booking.dev-seed", name = "enabled", havingValue = "true")
@RequiredArgsConstructor
public class DevSeedRunner implements ApplicationRunner {

    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;
    private final HotelRepository hotels;
    private final CatalogEvents catalogEvents;

    @Override
    public void run(ApplicationArguments args) {
        tx.executeWithoutResult(status -> {
            int newHotels = 0;
            newHotels += hotel(1, "HOTEL-001", 5L, "Sun Hotel Hanoi", "Hanoi", "21.028511", "105.804817");
            newHotels += hotel(2, "HOTEL-002", 5L, "Saigon Central Hotel", "HCM", "10.776889", "106.700806");
            newHotels += hotel(3, "HOTEL-003", 6L, "Lotus West Lake Hotel", "Hanoi", "21.058300", "105.823500");
            newHotels += hotel(4, "HOTEL-004", null, "Danang Riverside Hotel", "Da Nang", "16.054407", "108.202164");
            roomType(1, 1, "RT-STD-DBL", "Standard Double", 800_000, 8);
            roomType(2, 1, "RT-DLX-FAM", "Deluxe Family", 1_200_000, 7);
            roomType(3, 2, "RT-STD-TWN", "Standard Twin", 900_000, 6);
            roomType(4, 2, "RT-EXE-STE", "Executive Suite", 1_800_000, 3);
            roomType(5, 3, "RT-SUP-QN", "Superior Queen", 950_000, 4);
            roomType(6, 3, "RT-LKV-STE", "Lake View Suite", 1_500_000, 5);
            roomType(7, 4, "RT-BCH-STD", "Beach Standard", 1_100_000, 0); // sold out on purpose (negative tests)
            log.warn("DEV seed: {} demo hotel(s) inserted; inventory ensured for 90 days", newHotels);
        });
    }

    private int hotel(long id, String code, Long owner, String name, String location, String lat, String lng) {
        int inserted = jdbc.update("""
                INSERT IGNORE INTO hotels (id, external_code, owner_user_id, name, location, latitude, longitude)
                VALUES (?, ?, ?, ?, ?, ?, ?)""", id, code, owner, name, location, new java.math.BigDecimal(lat), new java.math.BigDecimal(lng));
        if (inserted == 1) {
            hotels.findById(id).ifPresent(catalogEvents::hotelUpserted);
        }
        return inserted;
    }

    private void roomType(long id, long hotelId, String code, String name, long price, int rooms) {
        jdbc.update("INSERT IGNORE INTO room_types (id, hotel_id, external_code, name, base_price_per_night) VALUES (?, ?, ?, ?, ?)",
                id, hotelId, code, name, price);
        LocalDate today = LocalDate.now(ZoneId.of("Asia/Ho_Chi_Minh"));
        jdbc.batchUpdate("INSERT IGNORE INTO room_inventory (room_type_id, stay_date, total_rooms) VALUES (?, ?, ?)",
                java.util.stream.IntStream.range(0, 90).mapToObj(d -> new Object[]{id, Date.valueOf(today.plusDays(d)), rooms}).toList());
    }
}
