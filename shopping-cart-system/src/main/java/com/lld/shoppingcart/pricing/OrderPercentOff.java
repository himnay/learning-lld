package com.lld.shoppingcart.pricing;

import com.lld.shoppingcart.model.Money;

/** {@code percent}% off the items, at most {@code cap} (null for no cap). */
public record OrderPercentOff(String label, int percent, Money cap) implements OrderPromotion {

    public OrderPercentOff {
        if (percent < 1 || percent > 100) {
            throw new IllegalArgumentException("percent must be 1 to 100");
        }
    }

    @Override
    public Money discountOn(Money itemsTotal) {
        Money discount = itemsTotal.percent(percent);
        return cap == null ? discount : Money.min(discount, cap);
    }
}
