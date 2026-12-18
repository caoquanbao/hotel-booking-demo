package com.hotelbooking.booking.payment;

import com.hotelbooking.common.web.ApiException;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Local payment simulator (profiles dev/test with payment.mode=MOCK only; the bean does not exist in prod). It plays
 * the provider: it builds a notification signed with the configured secret and sends it through the same verification
 * and state machine as a real IPN, so it cannot bypass any check (AUDIT SEC-01).
 */
@Tag(name = "Mock payment gateway (dev/test)")
@RestController
@Profile({"dev", "test"})
@ConditionalOnProperty(prefix = "payment", name = "mode", havingValue = "MOCK")
@RequestMapping("/api/mock-payments")
@RequiredArgsConstructor
public class MockPaymentController {

    private final PaymentRepository payments;
    private final PaymentGateways gateways;
    private final PaymentCallbackService callbacks;

    @Operation(summary = "Mock pay page: shows the order and how to complete it")
    @GetMapping("/{gateway}/{orderId}/pay")
    public Map<String, Object> pay(@PathVariable String gateway, @PathVariable String orderId) {
        Payment payment = load(gateway, orderId);
        Map<String, Object> response = new LinkedHashMap<>();
        response.put("gatewayName", payment.getProvider().name());
        response.put("orderId", orderId);
        response.put("amount", payment.getAmount());
        response.put("status", payment.getStatus().name());
        response.put("completeUrl", "/api/mock-payments/" + gateway + "/" + orderId + "/complete?result=success");
        return response;
    }

    @Operation(summary = "Simulate the provider notifying the result (success|failed)")
    @PostMapping("/{gateway}/{orderId}/complete")
    public Map<String, Object> complete(@PathVariable String gateway, @PathVariable String orderId,
                                        @RequestParam(defaultValue = "success") String result) {
        Payment payment = load(gateway, orderId);
        boolean success = switch (result.toLowerCase()) {
            case "success" -> true;
            case "failed", "fail", "cancel", "cancelled" -> false;
            default -> throw ApiException.badRequest("INVALID_RESULT", "result must be success or failed");
        };
        Map<String, String> ipn = gateways.get(payment.getProvider()).simulateCallback(payment, success);
        PaymentCallbackService.Outcome outcome = callbacks.handle(payment.getProvider(), ipn);
        return Map.of("orderId", orderId, "outcome", outcome.name());
    }

    @GetMapping("/{gateway}/{orderId}/return")
    public Map<String, Object> returnPage(@PathVariable String gateway, @PathVariable String orderId) {
        Payment payment = load(gateway, orderId);
        return Map.of("orderId", orderId, "status", payment.getStatus().name());
    }

    private Payment load(String gateway, String orderId) {
        PaymentProvider provider = PaymentProvider.parse(gateway);
        return payments.findByOrderId(orderId).filter(p -> p.getProvider() == provider)
                .orElseThrow(() -> ApiException.notFound("ORDER_NOT_FOUND", "Unknown order"));
    }
}
