package com.lld.ridesharing.payment;

import com.lld.ridesharing.model.Money;

/**
 * Card payments. Every call that moves money takes an idempotency key: a retry after a timeout returns the
 * first result instead of charging twice. Declines are not remembered, so a retry with another card works.
 */
public interface PaymentGateway {

    /** Holds {@code amount} on the card without taking it; returns the authorisation id. */
    String authorize(String idempotencyKey, String cardToken, Money amount);

    /** Takes up to the held amount and releases the rest. Capturing the same amount again does nothing. */
    void capture(String authorizationId, Money amount);

    /** Releases a hold that was never captured. */
    void voidAuthorization(String authorizationId);

    /** Takes {@code amount} at once; returns the payment id. */
    String charge(String idempotencyKey, String cardToken, Money amount);

    /** Returns part or all of a charge or capture to the card. */
    void refund(String idempotencyKey, String paymentId, Money amount);
}
