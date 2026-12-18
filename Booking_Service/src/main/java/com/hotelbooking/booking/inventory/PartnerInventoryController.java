package com.hotelbooking.booking.inventory;

import com.hotelbooking.booking.catalog.Hotel;
import com.hotelbooking.common.notification.NotificationRequests;
import com.hotelbooking.common.security.CurrentUser;
import com.hotelbooking.common.web.ApiException;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "Partner inventory")
@RestController
@RequestMapping("/api/v1/partners/inventory")
@RequiredArgsConstructor
public class PartnerInventoryController {

    private final PartnerInventorySyncService service;
    private final NotificationRequests notifications;
    private final TransactionTemplate transactionTemplate;

    @Operation(summary = "Push room inventory and restrictions for a hotel (owner of the hotel, admin, or a service with inventory.sync)")
    @PostMapping("/sync")
    @PreAuthorize("hasAnyRole('OWNER','ADMIN') or hasAuthority('SCOPE_inventory.sync')")
    public PartnerInventoryDtos.SyncResponse sync(@Valid @RequestBody PartnerInventoryDtos.SyncRequest request) {
        Hotel hotel = service.resolveHotel(request.hotelId());
        if (CurrentUser.hasRole("OWNER") && !CurrentUser.hasRole("ADMIN")
                && (hotel.getOwnerUserId() == null || hotel.getOwnerUserId() != CurrentUser.id())) {
            throw new ApiException(HttpStatus.FORBIDDEN, "NOT_HOTEL_OWNER", "You do not own this hotel");
        }
        try {
            PartnerInventorySyncService.Outcome outcome = service.apply(hotel, request);
            return new PartnerInventoryDtos.SyncResponse(request.requestId(), outcome.name(),
                    outcome == PartnerInventorySyncService.Outcome.DUPLICATE ? "Request already processed" : "Inventory updated");
        } catch (PartnerInventorySyncService.OversellException ex) {
            alertOversell(ex);
            throw ex;
        }
    }

    /** The sync transaction rolled back; the ops alert is written in its own transaction so it is not lost. */
    private void alertOversell(PartnerInventorySyncService.OversellException ex) {
        transactionTemplate.executeWithoutResult(status -> notifications.opsAlert("INVENTORY_ABNORMAL", "Hotel",
                String.valueOf(ex.alert().get("hotelId")), ex.alert(),
                "inventory-abnormal-" + ex.alert().get("requestId") + "-" + ex.alert().get("roomTypeId") + "-" + ex.alert().get("date")));
    }
}
