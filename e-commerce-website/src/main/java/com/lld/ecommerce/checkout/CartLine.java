package com.lld.ecommerce.checkout;

import com.lld.ecommerce.model.Money;

import java.util.Objects;

/** A line of the cart the shopper reviewed, with the price they saw. */
public record CartLine(String sku, int quantity, Money seenPrice) {

    public CartLine {
        Objects.requireNonNull(sku, "sku");
        Objects.requireNonNull(seenPrice, "seenPrice");
    }
}
