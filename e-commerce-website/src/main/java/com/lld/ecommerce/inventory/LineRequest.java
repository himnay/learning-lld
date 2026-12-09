package com.lld.ecommerce.inventory;

import java.util.Objects;

/** Units of one product that an order needs. */
public record LineRequest(String sku, int quantity) {

    public LineRequest {
        Objects.requireNonNull(sku, "sku");
        if (quantity <= 0) {
            throw new IllegalArgumentException("A quantity must be positive: " + quantity);
        }
    }
}
