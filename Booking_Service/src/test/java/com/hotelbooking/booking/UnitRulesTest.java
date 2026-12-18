package com.hotelbooking.booking;

import com.hotelbooking.booking.payment.MockPaymentController;
import com.hotelbooking.booking.payment.PaymentProperties;
import com.hotelbooking.booking.payment.Signatures;
import com.hotelbooking.booking.pricing.DiscountEngine;
import com.hotelbooking.booking.pricing.DiscountService;
import com.hotelbooking.booking.pricing.PricingResult;
import com.hotelbooking.booking.pricing.PricingService;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.Profile;

import java.lang.reflect.Method;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class UnitRulesTest {

    /** Expected values computed independently with Python's hmac/urllib (see PROGRESS.md M3). */
    @Test
    void vnpaySignatureMatchesIndependentImplementation() {
        Map<String, String> params = new LinkedHashMap<>();
        params.put("vnp_TxnRef", "VNPAY-1-abc");
        params.put("vnp_Amount", "150000000");
        params.put("vnp_OrderInfo", "Thanh toan booking 1");
        params.put("vnp_ResponseCode", "00");
        params.put("vnp_Empty", "");
        String canonical = Signatures.vnpayCanonical(params);
        assertThat(canonical).isEqualTo("vnp_Amount=150000000&vnp_OrderInfo=Thanh+toan+booking+1&vnp_ResponseCode=00&vnp_TxnRef=VNPAY-1-abc");
        assertThat(Signatures.hmacHex("HmacSHA512", "secret-key", canonical)).isEqualTo(
                "228cf52abf49e36b9675f4bd8df42869a2b6db1cb596b6114035a0a71c0ed620ab276a0885f361c0850309119897be6f4a0543799655251c1de89898fb93107c");
    }

    @Test
    void momoSignatureMatchesIndependentImplementation() throws Exception {
        Map<String, String> p = new LinkedHashMap<>();
        p.put("amount", "150000");
        p.put("extraData", "");
        p.put("message", "Successful.");
        p.put("orderId", "MOMO-1-x");
        p.put("orderInfo", "Booking 1");
        p.put("orderType", "momo_wallet");
        p.put("partnerCode", "MOMO");
        p.put("payType", "qr");
        p.put("requestId", "r1");
        p.put("responseTime", "1700000000000");
        p.put("resultCode", "0");
        p.put("transId", "123");
        Method raw = Class.forName("com.hotelbooking.booking.payment.MomoGateway").getDeclaredMethod("ipnRaw", Map.class, String.class);
        raw.setAccessible(true);
        String data = (String) raw.invoke(null, p, "AK");
        assertThat(Signatures.hmacHex("HmacSHA256", "momo-secret", data))
                .isEqualTo("0445ea8765e5e05d7fa4aac839c9f30104f8903d6c5837c5afe760f5b1c55872");
        assertThat(Signatures.matches("ABCDEF", "abcdef")).isTrue();
        assertThat(Signatures.matches("abcdef", "abcdee")).isFalse();
        assertThat(Signatures.matches("abcdef", null)).isFalse();
    }

    @Test
    void mockGatewayIsDevAndTestOnlyAndProdGuardRefusesIt() throws Exception {
        assertThat(MockPaymentController.class.getAnnotation(Profile.class).value()).containsExactlyInAnyOrder("dev", "test");
        PaymentProperties mock = new PaymentProperties();
        mock.setMode(PaymentProperties.Mode.MOCK);
        Method check = Class.forName("com.hotelbooking.booking.payment.PaymentSafetyGuard").getDeclaredMethod("check", PaymentProperties.class);
        check.setAccessible(true);
        assertThatThrownBy(() -> invoke(check, mock)).hasRootCauseInstanceOf(IllegalStateException.class);
        PaymentProperties noSecrets = new PaymentProperties();
        assertThatThrownBy(() -> invoke(check, noSecrets)).hasRootCauseInstanceOf(IllegalStateException.class);
    }

    private static void invoke(Method m, Object arg) throws Exception {
        m.invoke(null, arg);
    }

    @Test
    void pricingKeepsTheOriginalRules() {
        PricingService pricing = new PricingService(new DiscountEngine(new DiscountService()), 0.30);
        PricingResult small = pricing.calculatePrice(800_000);
        assertThat(small.promotionDiscount()).isEqualTo(80_000);
        assertThat(small.tierDiscount()).isZero();
        assertThat(small.finalPrice()).isEqualTo(720_000);
        assertThat(small.commissionAmount()).as("commission on the pre-discount base").isEqualTo(240_000);
        assertThat(small.hotelPayout()).isEqualTo(560_000);
        PricingResult big = pricing.calculatePrice(60_000_000);
        // 60M -10% = 54M; best tier >= 50M is 10% -> 5.4M; final 48.6M
        assertThat(big.finalPrice()).isEqualTo(48_600_000);
    }
}
