package com.hotelbooking.renter.ads;

import com.hotelbooking.common.security.CurrentUser;
import com.hotelbooking.common.web.ApiException;
import com.hotelbooking.renter.catalog.Hotels;
import com.hotelbooking.renter.config.RenterProperties;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;

/** Campaign lifecycle with ownership checks: only the hotel's owner (or an ADMIN) can advertise it. */
@Service
public class CampaignService {

    record Campaign(long id, long hotelId, long ownerUserId, BigDecimal bidPrice, BigDecimal dailyBudget, BigDecimal totalBudget,
                    String status, Instant startTime, Instant endTime) {
    }

    private static final RowMapper<Campaign> MAPPER = (rs, i) -> new Campaign(rs.getLong("id"), rs.getLong("hotel_id"),
            rs.getLong("owner_user_id"), rs.getBigDecimal("bid_price"), rs.getBigDecimal("daily_budget"),
            rs.getBigDecimal("total_budget"), rs.getString("status"),
            rs.getTimestamp("start_time").toInstant(), rs.getTimestamp("end_time").toInstant());

    private final JdbcTemplate jdbc;
    private final Hotels hotels;
    private final Wallets wallets;
    private final RenterProperties properties;
    private final java.time.Clock clock;

    public CampaignService(JdbcTemplate jdbc, Hotels hotels, Wallets wallets, RenterProperties properties, java.time.Clock clock) {
        this.jdbc = jdbc;
        this.hotels = hotels;
        this.wallets = wallets;
        this.properties = properties;
        this.clock = clock;
    }

    @Transactional
    public AdsDtos.CampaignResponse create(AdsDtos.CreateCampaignRequest request) {
        Hotels.Hotel hotel = hotels.requireOwned(request.hotelId());
        BigDecimal floor = properties.getAds().getFloorPrice();
        if (request.bidPrice().compareTo(floor) < 0) {
            throw ApiException.unprocessable("BID_BELOW_FLOOR", "bidPrice must be at least " + floor.toPlainString());
        }
        if (request.dailyBudget().compareTo(floor) < 0) {
            throw ApiException.unprocessable("BUDGET_BELOW_FLOOR", "dailyBudget must cover at least one click (" + floor.toPlainString() + ")");
        }
        BigDecimal totalBudget = request.totalBudget() == null ? request.dailyBudget() : request.totalBudget();
        if (request.bidPrice().scale() > 2 || request.dailyBudget().scale() > 2 || totalBudget.scale() > 2) {
            throw ApiException.badRequest("INVALID_AMOUNT", "Amounts have at most 2 decimals");
        }
        if (totalBudget.compareTo(request.dailyBudget()) < 0) {
            throw ApiException.unprocessable("TOTAL_BELOW_DAILY", "totalBudget must be at least dailyBudget");
        }
        if (!request.endTime().isAfter(request.startTime())) {
            throw ApiException.unprocessable("INVALID_CAMPAIGN_WINDOW", "endTime must be after startTime");
        }
        if (!request.endTime().isAfter(clock.instant())) {
            throw ApiException.unprocessable("INVALID_CAMPAIGN_WINDOW", "endTime must be in the future");
        }
        // the campaign belongs to the hotel's owner even when an ADMIN creates it
        long ownerUserId = hotel.ownerUserId() != null ? hotel.ownerUserId() : CurrentUser.id();
        GeneratedKeyHolder key = new GeneratedKeyHolder();
        jdbc.update(con -> {
            PreparedStatement ps = con.prepareStatement("""
                    INSERT INTO campaigns (hotel_id, owner_user_id, bid_price, daily_budget, total_budget, start_time, end_time, status, created_at)
                    VALUES (?, ?, ?, ?, ?, ?, ?, 'ACTIVE', ?)""", Statement.RETURN_GENERATED_KEYS);
            ps.setLong(1, hotel.hotelId());
            ps.setLong(2, ownerUserId);
            ps.setBigDecimal(3, request.bidPrice());
            ps.setBigDecimal(4, request.dailyBudget());
            ps.setBigDecimal(5, totalBudget);
            ps.setTimestamp(6, Timestamp.from(request.startTime()));
            ps.setTimestamp(7, Timestamp.from(request.endTime()));
            ps.setTimestamp(8, Timestamp.from(clock.instant()));
            return ps;
        }, key);
        long id = key.getKey().longValue();
        // the wallet is prepaid with the total budget (= one daily budget when not given, the original rule); spending is
        // capped per business day by the daily budget and overall by the wallet balance
        wallets.open(id, totalBudget, "fund:campaign:" + id);
        return response(find(id));
    }

    @Transactional
    public void pause(long campaignId) {
        Campaign campaign = requireOwnedCampaign(campaignId);
        int updated = jdbc.update("UPDATE campaigns SET status = 'PAUSED' WHERE id = ? AND status = 'ACTIVE'", campaignId);
        if (updated == 0 && !"PAUSED".equals(campaign.status())) {
            throw ApiException.conflict("CAMPAIGN_NOT_ACTIVE", "Only an active campaign can be paused");
        }
    }

    @Transactional(readOnly = true)
    public List<AdsDtos.CampaignResponse> active() {
        Timestamp now = Timestamp.from(clock.instant());
        String sql = "SELECT * FROM campaigns c WHERE c.status = 'ACTIVE' AND c.start_time <= ? AND c.end_time >= ?";
        List<Campaign> campaigns = CurrentUser.hasRole("ADMIN")
                ? jdbc.query(sql + " ORDER BY c.id", MAPPER, now, now)
                : jdbc.query(sql + " AND c.hotel_id IN (SELECT hotel_id FROM hotels WHERE owner_user_id = ?) ORDER BY c.id",
                MAPPER, now, now, CurrentUser.id());
        return campaigns.stream().map(this::response).toList();
    }

    @Transactional(readOnly = true)
    public AdsDtos.WalletResponse wallet(long campaignId) {
        requireOwnedCampaign(campaignId);
        Wallets.Balance balance = wallets.balance(campaignId)
                .orElseThrow(() -> ApiException.notFound("WALLET_NOT_FOUND", "Wallet not found"));
        return new AdsDtos.WalletResponse(campaignId, balance.balance(), balance.spentTotal(), wallets.ledger(campaignId, 50));
    }

    private Campaign requireOwnedCampaign(long campaignId) {
        Campaign campaign = find(campaignId);
        hotels.requireOwned(campaign.hotelId());
        return campaign;
    }

    private Campaign find(long id) {
        return jdbc.query("SELECT * FROM campaigns WHERE id = ?", MAPPER, id).stream().findFirst()
                .orElseThrow(() -> ApiException.notFound("CAMPAIGN_NOT_FOUND", "Campaign not found"));
    }

    private AdsDtos.CampaignResponse response(Campaign c) {
        BigDecimal remaining = wallets.balance(c.id()).map(Wallets.Balance::balance).orElse(BigDecimal.ZERO);
        java.time.LocalDate day = wallets.today();
        BigDecimal spentToday = wallets.spentOn(c.id(), day);
        BigDecimal dailyRemaining = c.dailyBudget().subtract(spentToday).min(remaining).max(BigDecimal.ZERO);
        return new AdsDtos.CampaignResponse(c.id(), c.hotelId(), c.bidPrice(), c.dailyBudget(), c.status(), c.startTime(),
                c.endTime(), remaining, c.totalBudget(), day, spentToday, dailyRemaining);
    }
}
