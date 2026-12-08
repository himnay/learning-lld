package com.lld.movieticket.model;

public enum BookingStatus {
    /** Seats are held (locked with a TTL); waiting for payment. */
    PENDING_PAYMENT,
    /** A confirm call is charging the user. Acts as a per-booking lock. */
    PAYMENT_IN_PROGRESS,
    CONFIRMED,
    CANCELLED,
    /** Hold TTL elapsed before payment. Terminal. */
    EXPIRED
}
