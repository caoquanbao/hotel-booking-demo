package com.hotelbooking.renter.kyc;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class VerificationController {

    /** {@code userId} is accepted for backward compatibility and ignored: the user is taken from the token. */
    public record RenterVerificationRequest(Long userId, @NotBlank @Size(max = 20) String cccd, @NotBlank @Size(max = 20) String mst,
                                            @NotBlank @Size(max = 16) String bankCode, @NotBlank @Size(max = 32) String bankAccount) {
    }

    public record DecisionRequest(@NotNull Boolean approved, @Size(max = 255) String accountHolderName, @Size(max = 255) String reason) {
    }

    private final VerificationService service;

    public VerificationController(VerificationService service) {
        this.service = service;
    }

    @PostMapping("/renter/verify")
    public VerificationService.VerificationResult verify(@Valid @RequestBody RenterVerificationRequest request) {
        return service.verify(new VerificationService.VerifyRequest(request.cccd(), request.mst(), request.bankCode(), request.bankAccount()));
    }

    @GetMapping("/renter/verify")
    public VerificationService.VerificationResult latest() {
        return service.latestForCurrentUser();
    }

    @PostMapping("/api/admin/renter-verifications/{id}/decision")
    public VerificationService.VerificationResult decide(@PathVariable long id, @Valid @RequestBody DecisionRequest request) {
        return service.decide(id, request.approved(), request.accountHolderName(), request.reason());
    }
}
