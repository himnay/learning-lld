package com.lld.shoppingcart.cart;

/** Who a cart belongs to: a signed-in customer, or a guest known only by the cart's id in a cookie. */
public record Owner(String customerId) {

    public static Owner guest() {
        return new Owner(null);
    }

    public static Owner customer(String customerId) {
        return new Owner(customerId);
    }

    public boolean isGuest() {
        return customerId == null;
    }
}
