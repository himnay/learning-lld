package com.lld.ecommerce;

/** A request the shop refuses. The message is written for the shopper or the operator, not for a log parser. */
public class CommerceException extends RuntimeException {

    public CommerceException(String message) {
        super(message);
    }
}
