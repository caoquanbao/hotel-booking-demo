package com.hotelbooking.renter;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import tools.jackson.databind.JsonNode;

import java.math.BigDecimal;
import java.sql.Date;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Daily budget (owner decision 2026-12-19): resets per business day in Asia/Ho_Chi_Minh, unused budget does not roll
 * over, and the total (prepaid) budget always caps the campaign. The clock is moved across local midnight.
 */
@Import(DailyBudgetTest.ClockOverride.class)
class DailyBudgetTest extends IntegrationTestBase {

    @TestConfiguration(proxyBeanMethods = false)
    static class ClockOverride {
        @Bean
        @Primary
        MutableClock mutableClock() {
            return new MutableClock();
        }
    }

    @Autowired
    MutableClock clock;

    @AfterEach
    void resetClock() {
        clock.set(Instant.now());
    }

    /** 23:59:58 local time (UTC+7) on the day after tomorrow, so the campaign window (real now ± days) contains it. */
    private static Instant justBeforeLocalMidnight() {
        LocalDate day = LocalDate.now(VN).plusDays(2);
        return day.plusDays(1).atStartOfDay(VN).toInstant().minusSeconds(2);
    }

    private long campaign(long owner, long hotelId, long bid, long daily, long total) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("hotelId", hotelId);
        body.put("bidPrice", bid);
        body.put("dailyBudget", daily);
        body.put("totalBudget", total);
        body.put("startTime", Instant.now().minus(1, ChronoUnit.HOURS).toString());
        body.put("endTime", Instant.now().plus(10, ChronoUnit.DAYS).toString());
        Res r = post("/ads/campaigns", body, ownerToken(owner));
        assertThat(r.status()).as(r.body().toString()).isEqualTo(200);
        assertThat(r.body().get("totalBudget").decimalValue()).isEqualByComparingTo(BigDecimal.valueOf(total));
        return r.body().get("id").asLong();
    }

    private List<String> impressions(String city, int n) {
        List<String> ids = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            Res r = post("/ads/auction/run", Map.of("city", city, "topN", 1), null);
            assertThat(r.status()).isEqualTo(200);
            if (r.body().isEmpty()) {
                break;
            }
            ids.add(r.body().get(0).get("impressionId").asString());
        }
        return ids;
    }

    private long charged(List<JsonNode> results) {
        return results.stream().filter(r -> r.get("charged").asBoolean()).count();
    }

    private BigDecimal spent(long campaignId, LocalDate day) {
        return jdbc.query("SELECT spent FROM campaign_daily_spend WHERE campaign_id = ? AND spend_date = ?",
                (rs, i) -> rs.getBigDecimal(1), campaignId, Date.valueOf(day)).stream().findFirst().orElse(BigDecimal.ZERO);
    }

    @Test
    void dailyBudgetResetsAtLocalMidnightWithoutRolloverAndTotalBudgetCapsTheCampaign() throws Exception {
        String city = city();
        long owner = nextId();
        // single bidder pays the 1,000 floor; 3 clicks per day, 10,000 prepaid in total
        long id = campaign(owner, hotel(owner, city, 4.0, 3), 1000, 3000, 10_000);
        Instant t0 = justBeforeLocalMidnight();
        LocalDate day1 = LocalDate.ofInstant(t0, VN);
        clock.set(t0);

        // day 1: 6 concurrent clicks, only the daily budget's worth is charged
        List<String> imps = impressions(city, 6);
        assertThat(imps).hasSize(6);
        List<JsonNode> r1 = race(6, i -> post("/ads/click", Map.of("impressionId", imps.get(i)), null).body());
        assertThat(charged(r1)).isEqualTo(3);
        assertThat(spent(id, day1)).isEqualByComparingTo("3000");
        assertThat(impressions(city, 1)).as("no ads once today's budget cannot pay the floor").isEmpty();
        assertThat(get("/ads/campaigns/" + id + "/wallet", ownerToken(owner)).body().get("balance").decimalValue())
                .isEqualByComparingTo("7000");

        // local midnight passes: a new day row, the budget is available again but nothing rolls over
        clock.advance(Duration.ofSeconds(3));
        LocalDate day2 = day1.plusDays(1);
        List<String> imps2 = impressions(city, 6);
        assertThat(imps2).as("campaign is back in the auction on the new day").isNotEmpty();
        List<JsonNode> r2 = race(imps2.size(), i -> post("/ads/click", Map.of("impressionId", imps2.get(i)), null).body());
        assertThat(charged(r2)).isEqualTo(3);
        assertThat(spent(id, day2)).isEqualByComparingTo("3000");
        assertThat(spent(id, day1)).as("previous day untouched").isEqualByComparingTo("3000");
        JsonNode view = get("/ads/campaigns/active", ownerToken(owner)).body().get(0);
        assertThat(view.get("businessDay").asString()).isEqualTo(day2.toString());
        assertThat(view.get("dailyRemaining").decimalValue()).isEqualByComparingTo("0");

        // day 3 spends its 3,000; on day 4 only 1,000 is left of the total although the daily budget allows 3,000
        clock.advance(Duration.ofDays(1));
        List<String> imps3 = impressions(city, 3);
        race(imps3.size(), i -> post("/ads/click", Map.of("impressionId", imps3.get(i)), null).body());
        clock.advance(Duration.ofDays(1));
        List<String> imps4 = impressions(city, 3);
        // impressions are free (cost per click), so all 3 are served; only one click can still be paid from the total
        assertThat(imps4).hasSize(3);
        List<JsonNode> r4 = race(imps4.size(), i -> post("/ads/click", Map.of("impressionId", imps4.get(i)), null).body());
        assertThat(charged(r4)).isEqualTo(1);
        assertThat(impressions(city, 1)).as("empty wallet leaves the auction").isEmpty();

        assertThat(balance(id)).isEqualByComparingTo("0");
        Map<String, Object> ledger = jdbc.queryForMap("""
                SELECT COUNT(*) AS n, SUM(amount) AS total FROM wallet_ledger WHERE campaign_id = ? AND entry_type = 'CLICK_CHARGE'""", id);
        assertThat(((Number) ledger.get("n")).longValue()).isEqualTo(10);
        assertThat((BigDecimal) ledger.get("total")).isEqualByComparingTo("-10000");
        assertThat(jdbc.queryForObject("SELECT SUM(spent) FROM campaign_daily_spend WHERE campaign_id = ?", BigDecimal.class, id))
                .as("daily rows reconcile with the ledger").isEqualByComparingTo("10000");
    }

    @Test
    void clicksStraddlingMidnightAreChargedToTheirOwnDay() throws Exception {
        String city = city();
        long owner = nextId();
        long id = campaign(owner, hotel(owner, city, 4.0, 3), 1000, 2000, 50_000);
        Instant t0 = justBeforeLocalMidnight();
        LocalDate day1 = LocalDate.ofInstant(t0, VN);
        clock.set(t0);
        List<String> imps = impressions(city, 8);
        // 8 clicks race while the clock crosses midnight halfway through
        List<JsonNode> results = race(8, i -> {
            if (i == 4) {
                clock.advance(Duration.ofSeconds(3));
            }
            return post("/ads/click", Map.of("impressionId", imps.get(i)), null).body();
        });
        BigDecimal d1 = spent(id, day1);
        BigDecimal d2 = spent(id, day1.plusDays(1));
        assertThat(d1).isLessThanOrEqualTo(new BigDecimal("2000"));
        assertThat(d2).isLessThanOrEqualTo(new BigDecimal("2000"));
        assertThat(d1.add(d2)).isEqualByComparingTo(BigDecimal.valueOf(charged(results) * 1000));
        assertThat(balance(id)).isEqualByComparingTo(new BigDecimal(50_000).subtract(d1).subtract(d2));
    }

    @Test
    void campaignWithoutTotalBudgetKeepsTheOriginalPrepaidRule() {
        long owner = nextId();
        long hotelId = hotel(owner, city(), 4.0, 3);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("hotelId", hotelId);
        body.put("bidPrice", 1000);
        body.put("dailyBudget", 5000);
        body.put("startTime", Instant.now().minus(1, ChronoUnit.HOURS).toString());
        body.put("endTime", Instant.now().plus(1, ChronoUnit.DAYS).toString());
        Res r = post("/ads/campaigns", body, ownerToken(owner));
        assertThat(r.status()).isEqualTo(200);
        assertThat(r.body().get("totalBudget").decimalValue()).isEqualByComparingTo("5000");
        assertThat(balance(r.body().get("id").asLong())).isEqualByComparingTo("5000");
        body.put("totalBudget", 4000);
        Res bad = post("/ads/campaigns", body, ownerToken(owner));
        assertThat(bad.status()).isEqualTo(422);
        assertThat(bad.body().get("code").asString()).isEqualTo("TOTAL_BELOW_DAILY");
    }
}
