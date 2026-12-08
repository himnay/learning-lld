package com.lld.atm.host;

/** The bank says the card is blocked (too many wrong PINs, reported stolen): the ATM must keep it. */
public class RetainCardException extends DeclinedException {

    public RetainCardException(String message) {
        super(message);
    }
}
