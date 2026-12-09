package com.lld.ecommerce.order;

import com.lld.ecommerce.model.Money;

/** A line as it was sold: the price is copied into the order and never changes after. */
public record PricedLine(String sku, String title, Money unitPrice, int quantity, boolean flashSale) {

    public Money amount() {
        return unitPrice.times(quantity);
    }
}
