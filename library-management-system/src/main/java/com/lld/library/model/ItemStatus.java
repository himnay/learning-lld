package com.lld.library.model;

public enum ItemStatus {
    AVAILABLE,
    ON_LOAN,
    /** Waiting on the hold shelf for one specific member. */
    ON_HOLD,
    LOST
}
