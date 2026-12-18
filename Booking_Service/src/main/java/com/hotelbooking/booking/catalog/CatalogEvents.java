package com.hotelbooking.booking.catalog;

import com.hotelbooking.common.outbox.OutboxWriter;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.Map;

/** Publishes catalogue changes; Renter keeps a read model of hotels and owners for campaigns and payouts. */
@Component
@RequiredArgsConstructor
public class CatalogEvents {

    public static final String HOTEL_UPSERTED = "catalog.hotel.upserted";
    public static final String RATING_UPDATED = "catalog.hotel.rating_updated";

    private final OutboxWriter outbox;

    public void hotelUpserted(Hotel hotel) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("hotelId", hotel.getId());
        payload.put("externalCode", hotel.getExternalCode());
        payload.put("ownerUserId", hotel.getOwnerUserId());
        payload.put("name", hotel.getName());
        payload.put("location", hotel.getLocation());
        outbox.append("Hotel", String.valueOf(hotel.getId()), HOTEL_UPSERTED, 1, payload);
    }

    /** Renter uses the weighted rating as the quality factor of the ad auction. */
    public void ratingUpdated(long hotelId, double rating, int reviewCount) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("hotelId", hotelId);
        payload.put("rating", rating);
        payload.put("reviewCount", reviewCount);
        outbox.append("Hotel", String.valueOf(hotelId), RATING_UPDATED, 1, payload);
    }
}
