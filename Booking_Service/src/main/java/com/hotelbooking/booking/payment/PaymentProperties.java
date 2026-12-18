package com.hotelbooking.booking.payment;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

@Getter
@Setter
@ConfigurationProperties(prefix = "payment")
public class PaymentProperties {

    public enum Mode {
        /** Local simulator (dev/test only): pay URLs point to /api/mock-payments, callbacks are signed with the configured secrets. */
        MOCK,
        /** Real provider endpoints (sandbox or production URLs from configuration). */
        GATEWAY
    }

    private Mode mode = Mode.GATEWAY;
    /** Public base URL of the API as the provider/browser sees it (IPN and return URLs are built from it). */
    private String publicBaseUrl = "http://localhost:8000";
    /** Frontend page the browser returns to after paying. */
    private String returnUrl = "http://localhost:3000/payment-result";
    private Duration connectTimeout = Duration.ofSeconds(3);
    private Duration readTimeout = Duration.ofSeconds(10);
    private Momo momo = new Momo();
    private Vnpay vnpay = new Vnpay();

    @Getter
    @Setter
    public static class Momo {
        private String partnerCode;
        private String accessKey;
        private String secretKey;
        private String createUrl = "https://test-payment.momo.vn/v2/gateway/api/create";
    }

    @Getter
    @Setter
    public static class Vnpay {
        private String tmnCode;
        private String secretKey;
        private String payUrl = "https://sandbox.vnpayment.vn/paymentv2/vpcpay.html";
    }
}
