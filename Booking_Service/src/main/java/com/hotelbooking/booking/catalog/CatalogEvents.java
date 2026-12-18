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
}
