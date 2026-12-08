package com.lld.shoppingcart.cart;

import java.util.List;

/** The customer's cart after sign-in, and anything that could not be carried over as it was. */
public record MergeResult(Cart cart, List<String> notices) {

    public MergeResult {
        notices = List.copyOf(notices);
    }
}
