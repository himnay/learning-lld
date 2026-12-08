package com.lld.atm;

/** A request the ATM or the bank refuses; the message is meant for the customer's screen. */
public class AtmException extends RuntimeException {

    public AtmException(String message) {
        super(message);
    }
}
