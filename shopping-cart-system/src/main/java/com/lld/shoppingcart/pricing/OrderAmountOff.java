package com.lld.shoppingcart.pricing;

import com.lld.shoppingcart.model.Money;

/** A fixed amount off the items, never more than they cost. */
public record OrderAmountOff(String label, Money amount) implements OrderPromotion {

    @Override
    public Money discountOn(Money itemsTotal) {
        return Money.min(amount, itemsTotal);
    }
}
