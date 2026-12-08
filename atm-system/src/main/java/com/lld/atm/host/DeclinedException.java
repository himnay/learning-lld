package com.lld.atm.host;

import com.lld.atm.AtmException;

/** The bank answered and said no: insufficient funds, daily limit, wrong PIN for a PIN change, and so on. */
public class DeclinedException extends AtmException {

    public DeclinedException(String message) {
        super(message);
    }
}
