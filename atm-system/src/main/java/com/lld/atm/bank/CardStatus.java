package com.lld.atm.bank;

public enum CardStatus {
    ACTIVE,
    /** Too many wrong PINs or reported lost or stolen: any ATM that sees it keeps it. */
    BLOCKED
}
