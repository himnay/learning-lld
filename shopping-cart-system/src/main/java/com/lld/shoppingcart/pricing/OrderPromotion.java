package com.lld.shoppingcart.pricing;

import com.lld.shoppingcart.model.Money;

/** An offer on the whole order, worked out on the items' total after item offers. */
public sealed interface OrderPromotion extends Promotion permits OrderPercentOff, OrderAmountOff, SpendThresholdOff {

    /** The discount on items worth {@code itemsTotal}; never more than {@code itemsTotal}. */
    Money discountOn(Money itemsTotal);

    @Override
    default Scope scope() {
        return Scope.ORDER;
    }
}
