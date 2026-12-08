package com.lld.fooddelivery.pricing;

import com.lld.fooddelivery.model.Money;

/** Amounts a coupon takes off the food and off the delivery fee. */
public record Discount(Money items, Money delivery) {

    public static final Discount NONE = new Discount(Money.ZERO, Money.ZERO);
}
