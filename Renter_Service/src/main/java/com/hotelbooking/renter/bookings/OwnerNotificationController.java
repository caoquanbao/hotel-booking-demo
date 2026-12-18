package com.hotelbooking.renter.bookings;

import com.hotelbooking.common.web.ApiException;
import com.hotelbooking.renter.catalog.Hotels;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
public class OwnerNotificationController {

    private final Hotels hotels;
    private final OwnerNotifications notifications;

    public OwnerNotificationController(Hotels hotels, OwnerNotifications notifications) {
        this.hotels = hotels;
        this.notifications = notifications;
    }

    @GetMapping("/renter/notifications")
    public List<OwnerNotifications.OwnerNotification> list(@RequestParam("hotelId") long hotelId,
                                                           @RequestParam(value = "limit", defaultValue = "50") int limit) {
        hotels.requireOwned(hotelId);
        return notifications.forHotel(hotelId, Math.max(1, Math.min(limit, 200)));
    }

    @PostMapping("/renter/notifications/{id}/read")
    public ResponseEntity<Void> markRead(@PathVariable long id, @RequestParam("hotelId") long hotelId) {
        hotels.requireOwned(hotelId);
        if (notifications.markRead(hotelId, id) == 0) {
            throw ApiException.notFound("NOTIFICATION_NOT_FOUND", "Notification not found");
        }
        return ResponseEntity.noContent().build();
    }
}
