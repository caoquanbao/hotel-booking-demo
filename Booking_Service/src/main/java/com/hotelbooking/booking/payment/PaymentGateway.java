package com.hotelbooking.booking.payment;

import java.math.BigDecimal;
import java.util.Map;

public interface PaymentGateway {

    PaymentProvider provider();

    /** Returns the URL the customer is sent to. May call the provider (MoMo), so never call it inside a DB transaction. */
    String createPayUrl(Payment payment, String clientIp, String orderInfo);

    /** Parses and verifies a provider notification (IPN). Never throws for bad input: returns signatureValid=false. */
    Callback parse(Map<String, String> params);

    /** Builds a correctly signed notification; used only by the dev/test simulator. */
    Map<String, String> simulateCallback(Payment payment, boolean success);

    record Callback(PaymentProvider provider, String orderId, boolean signatureValid, boolean success, BigDecimal amount,
                    String providerTxnId, String resultCode, Map<String, String> sanitizedPayload) {
    }
}
