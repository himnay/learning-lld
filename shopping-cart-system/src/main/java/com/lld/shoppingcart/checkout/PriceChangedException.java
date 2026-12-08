package com.lld.shoppingcart.checkout;

import com.lld.shoppingcart.CartException;
import com.lld.shoppingcart.pricing.PricedCart;

/** The total is no longer what the shopper reviewed (a price, an offer or a coupon changed): show the new one. */
public final class PriceChangedException extends CartException {

    private final transient PricedCart current;

    public PriceChangedException(String reason, PricedCart current) {
        super(reason + "; your total is now " + current.total() + ", please review your cart");
        this.current = current;
    }

    public PricedCart current() {
        return current;
    }
}
