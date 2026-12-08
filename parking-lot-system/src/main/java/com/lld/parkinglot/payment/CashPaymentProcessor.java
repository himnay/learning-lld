package com.lld.parkinglot.payment;

import java.math.BigDecimal;

/** Cash collected by an attendant or kiosk. Always succeeds in this model. */
public final class CashPaymentProcessor implements PaymentProcessor {

    @Override
    public PaymentMode mode() {
        return PaymentMode.CASH;
    }

    @Override
    public PaymentResult pay(String idempotencyKey, BigDecimal amount) {
        return PaymentResult.success("CASH-" + idempotencyKey);
    }
}
