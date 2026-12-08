package com.lld.shoppingcart;

/** A request the shop refuses; the message is meant for the shopper. */
public class CartException extends RuntimeException {

    public CartException(String message) {
        super(message);
    }
}
