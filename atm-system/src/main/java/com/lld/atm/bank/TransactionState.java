package com.lld.atm.bank;

public enum TransactionState {
    /** Being processed under the card's lock. */
    PENDING,
    /** Withdrawal approved; money held until the ATM reports what it paid out. */
    HELD,
    COMPLETED,
    DECLINED,
    /** Undone, or a reversal that arrived before its request (a tombstone that refuses the late request). */
    REVERSED
}
