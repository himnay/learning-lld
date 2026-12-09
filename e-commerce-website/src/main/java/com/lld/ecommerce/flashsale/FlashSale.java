package com.lld.ecommerce.flashsale;

import com.lld.ecommerce.model.Money;

import java.time.Instant;
import java.util.Objects;

/** A limited number of units of one product, at a special price, between two instants, with a limit per customer. */
public record FlashSale(String id, String sku, Money price, Instant start, Instant end, int units, int perCustomerLimit) {

    public FlashSale {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(sku, "sku");
        if (!end.isAfter(start)) {
            throw new IllegalArgumentException("A sale must end after it starts");
        }
        if (units <= 0 || perCustomerLimit <= 0 || !price.isPositive()) {
            throw new IllegalArgumentException("Units, the limit per customer and the price must be positive");
        }
    }
}
