package com.lld.bookstore.order;

import com.lld.bookstore.model.Money;

/** The card processor. All calls are idempotent by key: a retry after a timeout never charges or refunds twice. */
public interface PaymentGateway {

    /**
     * Charges the customer's saved card. Reusing a key with a different amount is an error, as it is at real
     * processors: a retry must repeat the original request exactly.
     *
     * @throws PaymentUnavailableException when the processor cannot say whether the card was charged
     */
    Charge charge(String key, String customerId, Money amount);

    /**
     * Gives back everything the charge with this key took, when its answer was lost and it is no longer wanted. If
     * the charge never went through, nothing happens.
     */
    void undo(String chargeKey);

    /** Returns part or all of a charge. */
    void refund(String key, String chargeId, Money amount);
}
