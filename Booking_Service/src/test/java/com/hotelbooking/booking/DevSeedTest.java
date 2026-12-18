package com.hotelbooking.booking;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

import static org.assertj.core.api.Assertions.assertThat;

/** The dev profile boots, seeds the demo catalogue with 90 days of inventory and announces hotels to Renter. */
@SpringBootTest
@ActiveProfiles({"test", "dev"})
@Import(TestInfrastructure.class)
class DevSeedTest {

    @Autowired
    JdbcTemplate jdbc;

    @Test
    void demoCatalogueIsSeeded() {
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM hotels WHERE id BETWEEN 1 AND 4", Integer.class)).isEqualTo(4);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM room_types WHERE id BETWEEN 1 AND 7", Integer.class)).isEqualTo(7);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM room_inventory WHERE room_type_id = 1", Integer.class)).isEqualTo(90);
        assertThat(jdbc.queryForObject("SELECT owner_user_id FROM hotels WHERE id = 3", Long.class)).isEqualTo(6L);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM outbox_events WHERE event_type = 'catalog.hotel.upserted'", Integer.class)).isEqualTo(4);
    }
}
