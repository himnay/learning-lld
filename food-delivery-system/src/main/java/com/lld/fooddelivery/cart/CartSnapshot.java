package com.lld.fooddelivery.cart;

import java.util.Map;

/** Immutable view of a cart. The version changes on every edit, so a quote can tell if the cart moved on. */
public record CartSnapshot(String restaurantId, Map<String, Integer> quantities, long version) {

    public boolean isEmpty() {
        return quantities.isEmpty();
    }
}
