package com.lld.ecommerce.catalog;

import com.lld.ecommerce.model.Money;

import java.util.Objects;

/** Something the shop sells, at its current price. Immutable: a price change makes a new value. */
public record Product(String sku, String title, Money price) {

    public Product {
        Objects.requireNonNull(sku, "sku");
        Objects.requireNonNull(title, "title");
        if (!price.isPositive()) {
            throw new IllegalArgumentException("A price must be positive: " + price);
        }
    }
}
