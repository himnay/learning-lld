package com.lld.fooddelivery.payment;

import com.lld.fooddelivery.model.Money;

/**
 * Card payments as authorise-then-capture: placing an order only holds the money; the amount actually
 * taken is decided later (full total on delivery, a cancellation fee, or nothing).
 */
public interface PaymentGateway {

    /** Holds {@code amount}. The same idempotency key returns the same approved authorisation. */
    Authorization authorize(String idempotencyKey, String customerId, Money amount);

    /** Takes {@code amount} (at most the held amount) and releases the rest. Repeating the same capture is a no-op. */
    void capture(String authorizationId, Money amount);

    /** Releases the whole hold. Repeating is a no-op. */
    void voidAuthorization(String authorizationId);

    /** Returns part of a captured amount, once per key. Total refunds never exceed what was captured. */
    void refund(String idempotencyKey, String authorizationId, Money amount);
}
