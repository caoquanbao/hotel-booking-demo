package com.hotelbooking.booking.payment;

import org.springframework.beans.factory.InitializingBean;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

/** Invariant 11: the application refuses to start under prod with the payment simulator or missing secrets. */
@Component
@Profile("prod")
public class PaymentSafetyGuard implements InitializingBean {

    private final PaymentProperties properties;

    public PaymentSafetyGuard(PaymentProperties properties) {
        this.properties = properties;
    }

    @Override
    public void afterPropertiesSet() {
        check(properties);
    }

    static void check(PaymentProperties p) {
        if (p.getMode() == PaymentProperties.Mode.MOCK) {
            throw new IllegalStateException("payment.mode=MOCK is not allowed in prod");
        }
        if (blank(p.getVnpay().getSecretKey()) || blank(p.getVnpay().getTmnCode())
                || blank(p.getMomo().getSecretKey()) || blank(p.getMomo().getAccessKey()) || blank(p.getMomo().getPartnerCode())) {
            throw new IllegalStateException("Payment provider credentials must be configured in prod");
        }
    }

    private static boolean blank(String s) {
        return s == null || s.isBlank();
    }
}
