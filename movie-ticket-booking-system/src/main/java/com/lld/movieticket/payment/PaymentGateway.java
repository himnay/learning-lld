package com.lld.movieticket.payment;

import java.math.BigDecimal;

public interface PaymentGateway {

    /** Idempotent per key: a retried call returns the first successful result without charging again. */
    PaymentResult charge(String idempotencyKey, String userId, BigDecimal amount);

    void refund(String paymentReference, BigDecimal amount);
}
