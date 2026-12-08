package com.lld.shoppingcart.cart;

/** A cart is edited while ACTIVE; MERGED (guest carts after sign-in) and CHECKED_OUT are final. */
public enum CartStatus {
    ACTIVE,
    MERGED,
    CHECKED_OUT;

    public boolean canMoveTo(CartStatus next) {
        return this == ACTIVE && next != ACTIVE;
    }
}
