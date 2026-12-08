package com.lld.shoppingcart.pricing;

import com.lld.shoppingcart.model.Money;
import com.lld.shoppingcart.model.Product;

/**
 * One unit of a cart line while offers are worked out. An item offer that uses a unit takes it, so no unit gets
 * two item offers (a unit that is free in "buy 2 get 1 free" is not also 10% off).
 */
public final class Unit {

    private final int line;
    private final Product product;
    private Money discount = Money.ZERO;
    private String takenBy;

    Unit(int line, Product product) {
        this.line = line;
        this.product = product;
    }

    void take(String offer, Money unitDiscount) {
        if (takenBy != null) {
            throw new IllegalStateException(product.sku() + " is already used by " + takenBy);
        }
        takenBy = offer;
        discount = unitDiscount;
    }

    public boolean isAvailable() {
        return takenBy == null;
    }

    public int line() {
        return line;
    }

    public String sku() {
        return product.sku();
    }

    public String category() {
        return product.category();
    }

    public Money price() {
        return product.price();
    }

    public Money discount() {
        return discount;
    }
}
