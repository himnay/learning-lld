package com.lld.ecommerce.payment;

import com.lld.ecommerce.model.Money;

/**
 * The card provider. Every call carries an idempotency key: a repeated key gets the first answer and changes
 * nothing. Any call may throw instead of answering (a timeout), in which case nobody knows whether it happened.
 */
public interface PaymentGateway {

    /** Places a hold for {@code amount} on the customer's card, as at checkout. */
    Authorization authorize(String key, String customerId, Money amount);

    /** Takes money from a hold, as when a parcel ships. Several captures may share one hold, up to its amount. */
    Capture capture(String key, String authorizationId, Money amount);

    /** Releases what is left of a hold. Money already captured stays captured. */
    void voidAuthorization(String key, String authorizationId);

    /** Returns money that was captured. */
    void refund(String key, String authorizationId, Money amount);
}
