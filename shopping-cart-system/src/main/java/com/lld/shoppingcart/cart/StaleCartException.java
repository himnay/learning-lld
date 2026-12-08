package com.lld.shoppingcart.cart;

import com.lld.shoppingcart.CartException;

/** The shopper acted on an older version of the cart (another device changed it): show them the current one. */
public final class StaleCartException extends CartException {

    private final transient Cart current;

    public StaleCartException(Cart current) {
        super("Your cart was changed on another device; please review it and try again");
        this.current = current;
    }

    public Cart current() {
        return current;
    }
}
