package com.lld.fooddelivery.model;

/** One line of a quote or order. The unit price is a snapshot: later menu price changes do not affect it. */
public record OrderLine(String itemId, String name, Money unitPrice, int quantity) {

    public OrderLine {
        if (quantity <= 0) {
            throw new IllegalArgumentException("Quantity must be positive");
        }
    }

    public Money total() {
        return unitPrice.times(quantity);
    }
}
