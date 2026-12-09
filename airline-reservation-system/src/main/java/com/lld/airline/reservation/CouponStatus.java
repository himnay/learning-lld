package com.lld.airline.reservation;

/** Where a booking stands on one of its flights (the coupon of an e-ticket). */
public enum CouponStatus {
    OPEN,
    CHECKED_IN,
    FLOWN,
    /** Did not check in before the gate closed. */
    NO_SHOW,
    /** A later flight given up because the party missed an earlier one. */
    FORFEITED
}
