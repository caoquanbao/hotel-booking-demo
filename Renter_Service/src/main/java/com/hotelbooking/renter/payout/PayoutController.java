package com.hotelbooking.renter.payout;

import com.hotelbooking.renter.config.RenterProperties;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;
import java.util.List;

@RestController
public class PayoutController {

    public record MarkPaidRequest(@NotBlank @Size(max = 100) String transferReference) {
    }

    public record MarkFailedRequest(@NotBlank @Size(max = 255) String reason) {
    }

    private final PayoutService payouts;
    private final RenterProperties properties;

    public PayoutController(PayoutService payouts, RenterProperties properties) {
        this.payouts = payouts;
        this.properties = properties;
    }

    @GetMapping("/renter/payouts")
    public List<PayoutService.Payout> list(@RequestParam("hotelId") long hotelId) {
        return payouts.forHotel(hotelId);
    }

    @GetMapping("/renter/payouts/{id}")
    public PayoutService.PayoutDetail detail(@PathVariable long id) {
        return payouts.detail(id);
    }

    @PostMapping("/api/admin/payouts/run")
    public PayoutService.RunResult run() {
        return payouts.run(LocalDate.now(properties.getZone()));
    }

    @PostMapping("/api/admin/payouts/{id}/mark-paid")
    public PayoutService.Payout markPaid(@PathVariable long id, @Valid @RequestBody MarkPaidRequest request) {
        return payouts.markPaid(id, request.transferReference().trim());
    }

    @PostMapping("/api/admin/payouts/{id}/mark-failed")
    public PayoutService.Payout markFailed(@PathVariable long id, @Valid @RequestBody MarkFailedRequest request) {
        return payouts.markFailed(id, request.reason().trim());
    }

    @PostMapping("/api/admin/payouts/{id}/retry")
    public PayoutService.Payout retry(@PathVariable long id) {
        return payouts.retry(id);
    }
}
