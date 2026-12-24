package com.lld.parkinglot.payment;

import java.math.BigDecimal;

public interface PaymentProcessor {

    PaymentMode mode();

    /**
     * Must be idempotent per {@code idempotencyKey}: if the network times out after the money
     * moved, retrying with the same key returns the original result instead of charging again.
     * An exception means "no answer": the money may or may not have moved.
     */
    PaymentResult pay(String idempotencyKey, BigDecimal amount);
}
