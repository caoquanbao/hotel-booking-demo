package com.hotelbooking.renter;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

class AdsIntegrationTest extends IntegrationTestBase {

    private List<JsonNode> auction(String city, Integer topN, List<Map<String, Object>> candidates) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("city", city);
        body.put("topN", topN);
        if (candidates != null) {
            body.put("candidateCampaigns", candidates);
        }
        Res r = post("/ads/auction/run", body, null);
        assertThat(r.status()).as(r.body().toString()).isEqualTo(200);
        List<JsonNode> items = new ArrayList<>();
        r.body().forEach(items::add);
        return items;
    }

    private Res click(String impressionId) {
        return post("/ads/click", Map.of("impressionId", impressionId), null);
    }

    // ---------------------------------------------------------------- campaigns & ownership

    @Test
    void openApiDocumentDescribesThePublicContract() {
        Res docs = get("/v3/api-docs", null);
        assertThat(docs.status()).isEqualTo(200);
        assertThat(docs.body().get("paths").propertyNames()).contains("/ads/campaigns", "/ads/auction/run", "/ads/click",
                "/ads/campaigns/{campaignId}/wallet", "/renter/verify", "/renter/payouts", "/api/admin/payouts/run");
    }

    @Test
    void ownerCreatesFundedCampaignAndOthersCannotTouchIt() {
        long owner = nextId();
        long hotel = hotel(owner, city(), 4.5, 10);
        long id = campaign(owner, hotel, 3000, 50_000);

        assertThat(balance(id)).isEqualByComparingTo("50000");
        Map<String, Object> fund = jdbc.queryForMap("SELECT entry_type, amount, balance_after, reference FROM wallet_ledger WHERE campaign_id = ?", id);
        assertThat(fund.get("entry_type")).isEqualTo("FUND");
        assertThat((BigDecimal) fund.get("amount")).isEqualByComparingTo("50000");
        assertThat(fund.get("reference")).isEqualTo("fund:campaign:" + id);

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("hotelId", hotel);
        body.put("bidPrice", 3000);
        body.put("dailyBudget", 50_000);
        body.put("startTime", Instant.now().toString());
        body.put("endTime", Instant.now().plus(1, ChronoUnit.DAYS).toString());
        long stranger = nextId();
        assertThat(post("/ads/campaigns", body, ownerToken(stranger)).body().get("code").asString()).isEqualTo("NOT_HOTEL_OWNER");
        assertThat(post("/ads/campaigns", body, ownerToken(stranger)).status()).isEqualTo(403);
        assertThat(post("/ads/campaigns", body, userToken(owner)).status()).isEqualTo(403);   // USER role cannot advertise
        assertThat(post("/ads/campaigns", body, null).status()).isEqualTo(401);
        assertThat(post("/ads/campaigns", body, adminToken()).status()).isEqualTo(200);      // ADMIN may act for the owner

        Map<String, Object> lowBid = new LinkedHashMap<>(body);
        lowBid.put("bidPrice", 999);
        assertThat(post("/ads/campaigns", lowBid, ownerToken(owner)).body().get("code").asString()).isEqualTo("BID_BELOW_FLOOR");
        Map<String, Object> badWindow = new LinkedHashMap<>(body);
        badWindow.put("endTime", Instant.now().minus(1, ChronoUnit.DAYS).toString());
        assertThat(post("/ads/campaigns", badWindow, ownerToken(owner)).status()).isEqualTo(422);
        Map<String, Object> unknownHotel = new LinkedHashMap<>(body);
        unknownHotel.put("hotelId", 999_999_999L);
        assertThat(post("/ads/campaigns", unknownHotel, ownerToken(owner)).status()).isEqualTo(404);

        // wallet and pause are owner-only; pausing twice is idempotent
        assertThat(get("/ads/campaigns/" + id + "/wallet", ownerToken(stranger)).status()).isEqualTo(403);
        assertThat(post("/ads/campaigns/" + id + "/pause", null, ownerToken(stranger)).status()).isEqualTo(403);
        assertThat(get("/ads/campaigns/" + id + "/wallet", ownerToken(owner)).body().get("ledger").size()).isEqualTo(1);
        assertThat(post("/ads/campaigns/" + id + "/pause", null, ownerToken(owner)).status()).isEqualTo(200);
        assertThat(post("/ads/campaigns/" + id + "/pause", null, ownerToken(owner)).status()).isEqualTo(200);

        // "active" lists only the caller's own campaigns
        long other = nextId();
        long otherCampaign = campaign(other, hotel(other, city(), 4, 1), 2000, 10_000);
        Set<Long> visible = new HashSet<>();
        get("/ads/campaigns/active", ownerToken(other)).body().forEach(n -> visible.add(n.get("id").asLong()));
        assertThat(visible).containsExactly(otherCampaign);
    }

    // ---------------------------------------------------------------- auction

    @Test
    void auctionRanksByBidAndServerSideRatingAndPricesInMoney() {
        String city = city();
        long o1 = nextId(), o2 = nextId(), o3 = nextId();
        long highRated = hotel(o1, city, 5.0, 50);
        long lowRated = hotel(o2, city, 1.0, 50);
        long mid = hotel(o3, city, 4.0, 20);
        long cHigh = campaign(o1, highRated, 3000, 100_000);
        long cLow = campaign(o2, lowRated, 3200, 100_000);    // higher bid, but quality 0.2
        long cMid = campaign(o3, mid, 2500, 100_000);
        long otherCity = campaign(o1, hotel(o1, city(), 5.0, 5), 9000, 100_000);

        // the client claims a perfect trust score for the low-rated hotel: it must be ignored
        List<JsonNode> result = auction(city.toLowerCase(), 5, List.of(
                Map.of("campaignId", cLow, "trustScore", 5.0), Map.of("campaignId", cHigh, "trustScore", 0.1),
                Map.of("campaignId", cMid, "trustScore", 0.1), Map.of("campaignId", otherCity, "trustScore", 5.0)));

        assertThat(result).extracting(n -> n.get("campaignId").asLong()).containsExactly(cHigh, cMid, cLow);
        assertThat(result).extracting(n -> n.get("slot").asInt()).containsExactly(1, 2, 3);
        for (int i = 0; i < result.size(); i++) {
            BigDecimal price = result.get(i).get("finalPrice").decimalValue();
            assertThat(price).isGreaterThanOrEqualTo(new BigDecimal("1000"));
            assertThat(price.stripTrailingZeros().scale()).isLessThanOrEqualTo(0);   // whole VND
        }
        // GSP: slot 1 pays less than its bid but more than the floor; the last slot pays the reserve price
        BigDecimal p1 = result.get(0).get("finalPrice").decimalValue();
        assertThat(p1).isGreaterThan(new BigDecimal("1000")).isLessThanOrEqualTo(new BigDecimal("3000"));
        assertThat(result.get(2).get("finalPrice").decimalValue()).isEqualByComparingTo("1000");

        // one impression row per slot, with the same price
        for (JsonNode item : result) {
            BigDecimal stored = jdbc.queryForObject("SELECT click_price FROM ad_impressions WHERE id = ?", BigDecimal.class,
                    item.get("impressionId").asString());
            assertThat(stored).isEqualByComparingTo(item.get("finalPrice").decimalValue());
        }

        // without a candidate list the whole city competes; paused, out-of-window and other-city campaigns never do
        jdbc.update("UPDATE campaigns SET status = 'PAUSED' WHERE id = ?", cMid);
        assertThat(auction(city, 5, null)).extracting(n -> n.get("campaignId").asLong()).containsExactly(cHigh, cLow);
        jdbc.update("UPDATE campaigns SET end_time = ? WHERE id = ?", ts(Instant.now().minusSeconds(5)), cLow);
        assertThat(auction(city, 5, null)).extracting(n -> n.get("campaignId").asLong()).containsExactly(cHigh);
    }

    @Test
    void auctionShowsOneAdPerHotelAndSkipsCampaignsThatCannotPayTheFloor() {
        String city = city();
        long owner = nextId();
        long h = hotel(owner, city, 4.0, 3);
        long strong = campaign(owner, h, 5000, 100_000);
        campaign(owner, h, 4000, 100_000);                       // same hotel: never shown together
        long poorOwner = nextId();
        long poor = campaign(poorOwner, hotel(poorOwner, city, 5.0, 3), 8000, 5000);
        jdbc.update("UPDATE campaign_wallets SET balance = 999 WHERE campaign_id = ?", poor);

        List<JsonNode> result = auction(city, 5, null);
        assertThat(result).extracting(n -> n.get("campaignId").asLong()).containsExactly(strong);

        // a campaign whose balance is below its bid competes with (and never pays more than) its balance
        jdbc.update("UPDATE campaign_wallets SET balance = 1500 WHERE campaign_id = ?", poor);
        List<JsonNode> capped = auction(city, 5, null);
        assertThat(capped).hasSize(2);
        capped.stream().filter(n -> n.get("campaignId").asLong() == poor)
                .forEach(n -> assertThat(n.get("finalPrice").decimalValue()).isLessThanOrEqualTo(new BigDecimal("1500")));

        assertThat(post("/ads/auction/run", Map.of("topN", 3), null).status()).isEqualTo(400);   // city is required
    }

    // ---------------------------------------------------------------- clicks & wallet

    @Test
    void clickChargesTheAuctionPriceExactlyOnce() throws Exception {
        String city = city();
        long owner = nextId();
        long campaignId = campaign(owner, hotel(owner, city, 4.0, 3), 3000, 20_000);
        JsonNode slot = auction(city, 1, null).getFirst();
        String impression = slot.get("impressionId").asString();
        BigDecimal price = slot.get("finalPrice").decimalValue();

        // 20 concurrent replays of the same token: exactly one charge
        List<JsonNode> results = race(20, i -> click(impression).body());
        assertThat(results.stream().filter(r -> r.get("charged").asBoolean()).count()).isEqualTo(1);
        assertThat(results.stream().filter(r -> r.get("duplicate").asBoolean()).count()).isEqualTo(19);
        assertThat(balance(campaignId)).isEqualByComparingTo(new BigDecimal("20000").subtract(price));
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM wallet_ledger WHERE reference = ?", Long.class, "click:" + impression)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM ads_click_log WHERE impression_id = ?", Long.class, impression)).isEqualTo(1);

        // a client-supplied price is not accepted any more; unknown and expired tokens are refused
        assertThat(post("/ads/click", Map.of("campaignId", campaignId, "hotelId", 1, "price", 1), null).status()).isEqualTo(400);
        assertThat(click("00000000-0000-0000-0000-000000000000").status()).isEqualTo(404);
        String expired = auction(city, 1, null).getFirst().get("impressionId").asString();
        jdbc.update("UPDATE ad_impressions SET expires_at = ? WHERE id = ?", ts(Instant.now().minusSeconds(1)), expired);
        assertThat(click(expired).status()).isEqualTo(410);
    }

    @Test
    void concurrentClicksNeverOverdrawTheWallet() throws Exception {
        String city = city();
        long owner = nextId();
        long campaignId = campaign(owner, hotel(owner, city, 4.0, 3), 1000, 10_500);   // single bidder pays the 1000 floor
        List<String> impressions = new ArrayList<>();
        for (int i = 0; i < 30; i++) {
            impressions.add(auction(city, 1, null).getFirst().get("impressionId").asString());
        }
        List<JsonNode> results = race(30, i -> click(impressions.get(i)).body());

        long charged = results.stream().filter(r -> r.get("charged").asBoolean()).count();
        assertThat(charged).isEqualTo(10);                                   // 10 × 1000 ≤ 10 500 < 11 × 1000
        assertThat(balance(campaignId)).isEqualByComparingTo("500");
        Map<String, Object> ledger = jdbc.queryForMap("""
                SELECT COUNT(*) AS n, SUM(amount) AS total FROM wallet_ledger WHERE campaign_id = ? AND entry_type = 'CLICK_CHARGE'""", campaignId);
        assertThat(((Number) ledger.get("n")).longValue()).isEqualTo(charged);
        assertThat((BigDecimal) ledger.get("total")).isEqualByComparingTo("-10000");
        assertThat(jdbc.queryForObject("SELECT spent_total FROM campaign_wallets WHERE campaign_id = ?", BigDecimal.class, campaignId))
                .isEqualByComparingTo("10000");
        // every click is logged, the uncharged ones with 0
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM ads_click_log WHERE campaign_id = ? AND charged = FALSE AND price_charged = 0",
                Long.class, campaignId)).isEqualTo(20);
        // and the campaign drops out of auctions once it cannot pay the floor
        assertThat(auction(city, 1, null)).isEmpty();
    }

    // ---------------------------------------------------------------- stats & suggestions

    @Test
    void statisticsAreCityScopedAndAdminOnly() {
        String city = city();
        for (long bid : new long[]{2000, 3000, 4000, 5000}) {
            long owner = nextId();
            campaign(owner, hotel(owner, city, 4.0, 3), bid, 50_000);
        }
        long elsewhere = nextId();
        campaign(elsewhere, hotel(elsewhere, city(), 4.0, 3), 90_000, 100_000);
        String impression = auction(city, 2, null).getFirst().get("impressionId").asString();
        click(impression);

        assertThat(post("/ads/analytics/aggregate?city=" + city, null, ownerToken(elsewhere)).status()).isEqualTo(403);
        JsonNode stats = post("/ads/analytics/aggregate?city=" + city, null, adminToken()).body();
        assertThat(stats.get("avgBid").decimalValue()).isEqualByComparingTo("3500");
        assertThat(stats.get("p50Bid").decimalValue()).isEqualByComparingTo("3000");
        assertThat(stats.get("p90Bid").decimalValue()).isEqualByComparingTo("5000");
        assertThat(stats.get("avgCtr").asDouble()).isEqualTo(0.5);           // 1 click / 2 impressions

        JsonNode suggestion = get("/ads/bid-suggestion?city=" + city, ownerToken(elsewhere)).body();
        assertThat(suggestion.get("avgBid").asString()).isEqualTo("3185-3710");
        assertThat(suggestion.get("estimatedClicks").asInt()).isEqualTo(600);
        assertThat(get("/ads/bid-suggestion?city=Nowhere-" + nextId(), ownerToken(elsewhere)).body().get("recommendedTop1").asString())
                .isEqualTo("7030-7918");
        assertThat(get("/ads/bid-suggestion?city=" + city, null).status()).isEqualTo(401);
    }
}
