package com.lld.ecommerce.checkout;

/** What the shopper is told when checkout returns (a refusal is an exception instead). */
public enum CheckoutStatus {
    /** The order is placed. */
    CONFIRMED,
    /** The card provider has not answered yet; the stock stays held and the shopper is emailed either way. */
    PENDING
}
