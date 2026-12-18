package com.hotelbooking.booking.inventory;

import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

/** Wire format of the partner (channel manager) inventory sync API, unchanged from the original Renter endpoint. */
public final class PartnerInventoryDtos {

    private PartnerInventoryDtos() {
    }

    public record SyncRequest(
            @NotBlank @Size(max = 128) @JsonProperty("request_id") String requestId,
            @NotBlank @JsonProperty("schema_version") String schemaVersion,
            @NotNull @JsonProperty("timestamp") Instant timestamp,
            @NotBlank @JsonProperty("timezone") String timezone,
            @NotBlank @Size(max = 64) @JsonProperty("hotel_id") String hotelId,
            @NotBlank @JsonProperty("source") String source,
            @NotEmpty @Size(max = 200) @Valid @JsonProperty("inventories") List<Item> inventories) {
    }

    public record Item(
            @NotBlank @Size(max = 64) @JsonProperty("room_type_id") String roomTypeId,
            @NotBlank @JsonProperty("rate_plan_id") String ratePlanId,
            @NotNull @Valid @JsonProperty("date_range") DateRange dateRange,
            @NotNull @Min(0) @Max(10_000) @JsonProperty("total_inventory") Integer totalInventory,
            @NotBlank @JsonProperty("status") String status,
            @Valid @JsonProperty("restrictions") Restrictions restrictions) {
    }

    public record DateRange(@NotNull @JsonProperty("start") LocalDate start,
                            @NotNull @JsonProperty("end") LocalDate end) {
    }

    public record Restrictions(@Min(1) @JsonProperty("min_stay") Integer minStay,
                               @Min(1) @JsonProperty("max_stay") Integer maxStay,
                               @JsonProperty("closed_to_arrival") Boolean closedToArrival,
                               @JsonProperty("closed_to_departure") Boolean closedToDeparture) {
    }

    public record SyncResponse(@JsonProperty("request_id") String requestId, @JsonProperty("status") String status,
                               @JsonProperty("message") String message) {
    }
}
