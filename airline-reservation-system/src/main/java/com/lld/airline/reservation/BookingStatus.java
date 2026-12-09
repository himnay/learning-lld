package com.lld.airline.reservation;

public enum BookingStatus {
    /** Waiting for seats in one fare class; holds nothing yet. */
    WAITLISTED("waitlisted"),
    /** Seats held, payment due before the hold ends. */
    HELD("held"),
    /** A payment is running: the hold cannot expire under it. */
    PAYMENT_PENDING("awaiting payment"),
    /** Paid; every traveller has a ticket number. */
    TICKETED("ticketed"),
    CANCELLED("cancelled"),
    /** Not paid in time, or the waitlisted flight left. */
    EXPIRED("expired");

    private final String label;

    BookingStatus(String label) {
        this.label = label;
    }

    public String label() {
        return label;
    }
}
