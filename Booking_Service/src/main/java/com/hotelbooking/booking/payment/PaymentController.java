package com.hotelbooking.booking.payment;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Public provider notification endpoints. They are unauthenticated by design; trust comes only from the provider
 * signature, the order lookup and the amount check in {@link PaymentCallbackService}.
 */
@Tag(name = "Payments")
@RestController
@RequestMapping("/api/payments")
@RequiredArgsConstructor
public class PaymentController {

    private final PaymentCallbackService callbacks;

    @Operation(summary = "VNPay IPN (GET with signed query parameters)")
    @GetMapping("/vnpay/ipn")
    public Map<String, String> vnpayIpn(@RequestParam Map<String, String> params) {
        PaymentCallbackService.Outcome outcome = callbacks.handle(PaymentProvider.VNPAY, params);
        return switch (outcome) {
            case CONFIRMED, FAILED, LATE_PAYMENT_REFUND -> vnp("00", "Confirm Success");
            case DUPLICATE -> vnp("02", "Order already confirmed");
            case INVALID_SIGNATURE -> vnp("97", "Invalid signature");
            case ORDER_NOT_FOUND -> vnp("01", "Order not found");
            case AMOUNT_MISMATCH -> vnp("04", "Invalid amount");
            case ERROR -> vnp("99", "Unknown error");
        };
    }

    @Operation(summary = "MoMo IPN (POST JSON). 204 when accepted")
    @PostMapping(value = "/momo/ipn", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<Void> momoIpn(@RequestBody Map<String, Object> body) {
        PaymentCallbackService.Outcome outcome = callbacks.handle(PaymentProvider.MOMO, stringify(body));
        return switch (outcome) {
            case INVALID_SIGNATURE, AMOUNT_MISMATCH, ORDER_NOT_FOUND -> ResponseEntity.badRequest().build();
            default -> ResponseEntity.noContent().build();
        };
    }

    /** Original combined endpoint, kept for compatibility. Provider is detected from the parameters; signatures are required. */
    @Operation(summary = "Legacy combined callback (provider detected from parameters)")
    @PostMapping(value = "/callback", consumes = {MediaType.APPLICATION_JSON_VALUE, MediaType.APPLICATION_FORM_URLENCODED_VALUE})
    public ResponseEntity<Map<String, Object>> legacyPost(@RequestBody(required = false) Map<String, Object> body,
                                                          @RequestParam Map<String, String> params) {
        Map<String, String> payload = new HashMap<>(params);
        if (body != null) {
            payload.putAll(stringify(body));
        }
        return legacy(payload);
    }

    @GetMapping("/callback")
    public ResponseEntity<Map<String, Object>> legacyGet(@RequestParam Map<String, String> params) {
        return legacy(params);
    }

    private ResponseEntity<Map<String, Object>> legacy(Map<String, String> payload) {
        PaymentProvider provider = payload.containsKey("vnp_TxnRef") ? PaymentProvider.VNPAY
                : payload.containsKey("orderId") ? PaymentProvider.MOMO : null;
        if (provider == null) {
            return ResponseEntity.badRequest().body(Map.of("success", false, "outcome", "UNKNOWN_PROVIDER"));
        }
        PaymentCallbackService.Outcome outcome = callbacks.handle(provider, payload);
        Map<String, Object> response = new LinkedHashMap<>();
        response.put("success", outcome == PaymentCallbackService.Outcome.CONFIRMED);
        response.put("outcome", outcome.name());
        return outcome == PaymentCallbackService.Outcome.INVALID_SIGNATURE
                ? ResponseEntity.badRequest().body(response) : ResponseEntity.ok(response);
    }

    private static Map<String, String> vnp(String code, String message) {
        return Map.of("RspCode", code, "Message", message);
    }

    private static Map<String, String> stringify(Map<String, Object> body) {
        Map<String, String> out = new HashMap<>();
        body.forEach((k, v) -> out.put(k, v == null ? null : String.valueOf(v)));
        return out;
    }
}
