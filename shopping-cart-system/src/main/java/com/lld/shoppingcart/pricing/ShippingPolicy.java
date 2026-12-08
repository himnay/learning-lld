package com.lld.shoppingcart.pricing;

import com.lld.shoppingcart.model.Money;

/** A flat delivery fee, free once the items cost at least {@code freeFrom} after discounts. */
public record ShippingPolicy(Money fee, Money freeFrom) {

    public Money feeFor(Money itemsTotal, boolean hasItems) {
        return !hasItems || itemsTotal.compareTo(freeFrom) >= 0 ? Money.ZERO : fee;
    }
}
