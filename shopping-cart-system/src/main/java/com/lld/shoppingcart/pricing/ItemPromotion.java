package com.lld.shoppingcart.pricing;

import com.lld.shoppingcart.model.Money;

import java.util.List;

/** An offer on particular units. It may only use units no earlier item offer has taken. */
public sealed interface ItemPromotion extends Promotion permits CategoryPercentOff, BuyXGetYFree, BundleAmountOff {

    /** Takes the units it discounts and returns the total discount given. */
    Money apply(List<Unit> units);

    @Override
    default Scope scope() {
        return Scope.ITEM;
    }
}
