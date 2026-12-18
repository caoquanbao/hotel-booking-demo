package com.hotelbooking.booking.payment;

import com.hotelbooking.common.web.ApiException;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/**
 * MoMo v2 (captureWallet). Create and IPN messages are signed with HMAC-SHA256 over a fixed, alphabetically ordered
 * field string. Success = resultCode 0. The real create call is implemented per MoMo's public v2 contract but has not
 * been exercised against MoMo (no merchant credentials in this project).
 */
@Component
public class MomoGateway implements PaymentGateway {

    private final PaymentProperties properties;
    private final RestClient restClient;

    public MomoGateway(PaymentProperties properties) {
        this.properties = properties;
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(properties.getConnectTimeout());
        factory.setReadTimeout(properties.getReadTimeout());
        this.restClient = RestClient.builder().requestFactory(factory).build();
    }

    @Override
    public PaymentProvider provider() {
        return PaymentProvider.MOMO;
    }

    @Override
    public String createPayUrl(Payment payment, String clientIp, String orderInfo) {
        if (properties.getMode() == PaymentProperties.Mode.MOCK) {
            return properties.getPublicBaseUrl() + "/api/mock-payments/momo/" + payment.getOrderId() + "/pay";
        }
        PaymentProperties.Momo momo = properties.getMomo();
        String requestId = UUID.randomUUID().toString();
        String amount = payment.getAmount().setScale(0, java.math.RoundingMode.UNNECESSARY).toPlainString();
        String ipnUrl = properties.getPublicBaseUrl() + "/api/payments/momo/ipn";
        String raw = "accessKey=" + momo.getAccessKey() + "&amount=" + amount + "&extraData=&ipnUrl=" + ipnUrl
                + "&orderId=" + payment.getOrderId() + "&orderInfo=" + orderInfo + "&partnerCode=" + momo.getPartnerCode()
                + "&redirectUrl=" + properties.getReturnUrl() + "&requestId=" + requestId + "&requestType=captureWallet";
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("partnerCode", momo.getPartnerCode());
        body.put("requestId", requestId);
        body.put("amount", Long.parseLong(amount));
        body.put("orderId", payment.getOrderId());
        body.put("orderInfo", orderInfo);
        body.put("redirectUrl", properties.getReturnUrl());
        body.put("ipnUrl", ipnUrl);
        body.put("requestType", "captureWallet");
        body.put("extraData", "");
        body.put("lang", "vi");
        body.put("signature", Signatures.hmacHex("HmacSHA256", momo.getSecretKey(), raw));
        try {
            Map<?, ?> response = restClient.post().uri(momo.getCreateUrl()).contentType(MediaType.APPLICATION_JSON)
                    .body(body).retrieve().body(Map.class);
            Object payUrl = response == null ? null : response.get("payUrl");
            if (payUrl == null) {
                throw new ApiException(HttpStatus.BAD_GATEWAY, "PAYMENT_PROVIDER_ERROR", "MoMo did not return a payUrl");
            }
            return payUrl.toString();
        } catch (RestClientException ex) {
            throw new ApiException(HttpStatus.BAD_GATEWAY, "PAYMENT_PROVIDER_UNAVAILABLE", "MoMo is unavailable, retry later");
        }
    }

    @Override
    public Callback parse(Map<String, String> p) {
        String raw = ipnRaw(p, properties.getMomo().getAccessKey());
        boolean valid = Signatures.matches(Signatures.hmacHex("HmacSHA256", properties.getMomo().getSecretKey(), raw), p.get("signature"));
        BigDecimal amount = null;
        try {
            amount = new BigDecimal(p.get("amount"));
        } catch (RuntimeException ignored) {
            // treated as an amount mismatch
        }
        Map<String, String> sanitized = new LinkedHashMap<>(p);
        sanitized.remove("signature");
        return new Callback(provider(), p.get("orderId"), valid, "0".equals(p.get("resultCode")), amount, p.get("transId"),
                p.get("resultCode"), sanitized);
    }

    @Override
    public Map<String, String> simulateCallback(Payment payment, boolean success) {
        Map<String, String> p = new LinkedHashMap<>();
        p.put("partnerCode", properties.getMomo().getPartnerCode());
        p.put("orderId", payment.getOrderId());
        p.put("requestId", UUID.randomUUID().toString());
        p.put("amount", payment.getAmount().setScale(0, java.math.RoundingMode.UNNECESSARY).toPlainString());
        p.put("orderInfo", "Booking " + payment.getBookingId());
        p.put("orderType", "momo_wallet");
        p.put("transId", success ? String.valueOf(Math.abs(UUID.randomUUID().getLeastSignificantBits() % 10_000_000_000L)) : "0");
        p.put("resultCode", success ? "0" : "1006");
        p.put("message", success ? "Successful." : "Transaction denied by user.");
        p.put("payType", "qr");
        p.put("responseTime", String.valueOf(System.currentTimeMillis()));
        p.put("extraData", "");
        p.put("signature", Signatures.hmacHex("HmacSHA256", properties.getMomo().getSecretKey(), ipnRaw(p, properties.getMomo().getAccessKey())));
        return p;
    }

    static String ipnRaw(Map<String, String> p, String accessKey) {
        return "accessKey=" + accessKey + "&amount=" + v(p, "amount") + "&extraData=" + v(p, "extraData")
                + "&message=" + v(p, "message") + "&orderId=" + v(p, "orderId") + "&orderInfo=" + v(p, "orderInfo")
                + "&orderType=" + v(p, "orderType") + "&partnerCode=" + v(p, "partnerCode") + "&payType=" + v(p, "payType")
                + "&requestId=" + v(p, "requestId") + "&responseTime=" + v(p, "responseTime") + "&resultCode=" + v(p, "resultCode")
                + "&transId=" + v(p, "transId");
    }

    private static String v(Map<String, String> p, String key) {
        String value = p.get(key);
        return value == null ? "" : value;
    }
}
