package com.lld.movieticket.payment;

import java.math.BigDecimal;

public interface PaymentGateway {

    /** Idempotent per key: a retried call returns the first successful result without charging again. */
    PaymentResult charge(String idempotencyKey, String userId, BigDecimal amount);

    /**
     * Gives money back for the charge made with this key. Safe to repeat: there is one refund per
     * charge. If that charge never went through, nothing happens.
     */
    void refund(String idempotencyKey, BigDecimal amount);
}
