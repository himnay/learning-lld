package com.lld.shoppingcart.pricing;

import com.lld.shoppingcart.model.Money;

/** An offer that saved money on this cart; {@code couponCode} is null for automatic offers. */
public record AppliedOffer(String label, String couponCode, Money amount) {

    public boolean isCoupon() {
        return couponCode != null;
    }
}
