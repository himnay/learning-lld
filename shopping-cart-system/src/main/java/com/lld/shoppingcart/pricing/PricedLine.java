package com.lld.shoppingcart.pricing;

import com.lld.shoppingcart.model.Money;

/**
 * A cart line priced: {@code discount} holds the line's item offers plus its share of order offers, so
 * {@code net} is what the line really costs before tax, and a return of the line refunds exactly that.
 */
public record PricedLine(String sku, String name, int quantity, Money unitPrice, Money subtotal, Money discount,
                         Money net, Money tax) {

    public Money total() {
        return net.plus(tax);
    }
}
