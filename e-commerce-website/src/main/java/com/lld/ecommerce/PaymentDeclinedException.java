package com.lld.ecommerce;

/** The card was declined. Stock and any flash-sale claim are given back; nothing was charged. */
public final class PaymentDeclinedException extends CommerceException {

    public PaymentDeclinedException(String reason) {
        super("The card was declined (" + reason + "); nothing was charged and the items were released");
    }
}
