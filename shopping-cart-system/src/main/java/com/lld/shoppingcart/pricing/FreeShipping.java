package com.lld.shoppingcart.pricing;

/** Removes the delivery fee. */
public record FreeShipping(String label) implements Promotion {

    @Override
    public Scope scope() {
        return Scope.SHIPPING;
    }
}
