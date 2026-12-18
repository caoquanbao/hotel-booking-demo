package com.hotelbooking.renter.controller;

import com.hotelbooking.renter.dto.BookingNotificationRequest;
import com.hotelbooking.renter.entity.OwnerNotification;
import com.hotelbooking.renter.service.NotificationService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequiredArgsConstructor
public class RenterNotificationController {

    private final NotificationService notificationService;

    @PostMapping("/internal/renter/booking-notification")
    public ResponseEntity<Void> receiveBookingNotification(@RequestBody BookingNotificationRequest request) {
        notificationService.createOwnerNotification(request);
        return ResponseEntity.ok().build();
    }

    @GetMapping("/renter/notifications")
    public ResponseEntity<List<OwnerNotification>> listNotifications(@RequestParam("hotelId") Long hotelId) {
        return ResponseEntity.ok(notificationService.listNotifications(hotelId));
    }
}
