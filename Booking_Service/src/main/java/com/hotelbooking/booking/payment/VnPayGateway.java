package com.hotelbooking.booking.payment;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/**
 * VNPay 2.1.0: requests and IPNs are signed with HMAC-SHA512 over the sorted, URL-encoded parameters (excluding
 * vnp_SecureHash / vnp_SecureHashType). Amount is sent in VND x 100. Success = vnp_ResponseCode 00 and vnp_TransactionStatus 00.
 */
@Component
@RequiredArgsConstructor
public class VnPayGateway implements PaymentGateway {

    private static final DateTimeFormatter TS = DateTimeFormatter.ofPattern("yyyyMMddHHmmss");
    private static final ZoneId VN = ZoneId.of("Asia/Ho_Chi_Minh");

    private final PaymentProperties properties;

    @Override
    public PaymentProvider provider() {
        return PaymentProvider.VNPAY;
    }

    @Override
    public String createPayUrl(Payment payment, String clientIp, String orderInfo) {
        if (properties.getMode() == PaymentProperties.Mode.MOCK) {
            return properties.getPublicBaseUrl() + "/api/mock-payments/vnpay/" + payment.getOrderId() + "/pay";
        }
        ZonedDateTime now = ZonedDateTime.now(VN);
        Map<String, String> params = new HashMap<>();
        params.put("vnp_Version", "2.1.0");
        params.put("vnp_Command", "pay");
        params.put("vnp_TmnCode", properties.getVnpay().getTmnCode());
        params.put("vnp_Amount", toVnpAmount(payment.getAmount()));
        params.put("vnp_CurrCode", "VND");
        params.put("vnp_TxnRef", payment.getOrderId());
        params.put("vnp_OrderInfo", orderInfo);
        params.put("vnp_OrderType", "other");
        params.put("vnp_Locale", "vn");
        params.put("vnp_ReturnUrl", properties.getReturnUrl());
        params.put("vnp_IpAddr", clientIp == null ? "127.0.0.1" : clientIp);
        params.put("vnp_CreateDate", now.format(TS));
        params.put("vnp_ExpireDate", now.plusMinutes(15).format(TS));
        String query = Signatures.vnpayCanonical(params);
        String hash = Signatures.hmacHex("HmacSHA512", properties.getVnpay().getSecretKey(), query);
        return properties.getVnpay().getPayUrl() + "?" + query + "&vnp_SecureHash=" + hash;
    }

    @Override
    public Callback parse(Map<String, String> params) {
        Map<String, String> signed = new HashMap<>(params);
        String provided = signed.remove("vnp_SecureHash");
        signed.remove("vnp_SecureHashType");
        String expected = Signatures.hmacHex("HmacSHA512", properties.getVnpay().getSecretKey(), Signatures.vnpayCanonical(signed));
        boolean valid = Signatures.matches(expected, provided);
        boolean success = "00".equals(params.get("vnp_ResponseCode")) && "00".equals(params.get("vnp_TransactionStatus"));
        BigDecimal amount = null;
        try {
            amount = new BigDecimal(params.get("vnp_Amount")).movePointLeft(2);
        } catch (RuntimeException ignored) {
            // treated as an amount mismatch
        }
        return new Callback(provider(), params.get("vnp_TxnRef"), valid, success, amount, params.get("vnp_TransactionNo"),
                params.get("vnp_ResponseCode"), new LinkedHashMap<>(signed));
    }

    @Override
    public Map<String, String> simulateCallback(Payment payment, boolean success) {
        Map<String, String> params = new HashMap<>();
        params.put("vnp_TmnCode", properties.getVnpay().getTmnCode());
        params.put("vnp_Amount", toVnpAmount(payment.getAmount()));
        params.put("vnp_TxnRef", payment.getOrderId());
        params.put("vnp_ResponseCode", success ? "00" : "24");
        params.put("vnp_TransactionStatus", success ? "00" : "02");
        params.put("vnp_TransactionNo", success ? String.valueOf(Math.abs(UUID.randomUUID().getLeastSignificantBits() % 100_000_000L)) : "0");
        params.put("vnp_PayDate", ZonedDateTime.now(VN).format(TS));
        params.put("vnp_BankCode", "NCB");
        params.put("vnp_SecureHash", Signatures.hmacHex("HmacSHA512", properties.getVnpay().getSecretKey(), Signatures.vnpayCanonical(params)));
        return params;
    }

    static String toVnpAmount(BigDecimal amount) {
        return amount.movePointRight(2).setScale(0, java.math.RoundingMode.UNNECESSARY).toPlainString();
    }
}
