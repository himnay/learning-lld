package com.lld.shoppingcart.cart;

import com.lld.shoppingcart.model.Money;

/** A product in the cart: how many, and the price the shopper last saw for it. */
public record CartLine(String sku, int quantity, Money priceSeen) {

    public CartLine {
        if (quantity < 1) {
            throw new IllegalArgumentException("A cart line needs at least one unit");
        }
    }

    public CartLine withQuantity(int newQuantity, Money price) {
        return new CartLine(sku, newQuantity, price);
    }
}
