package com.lld.ridesharing.ride;

/** Life of a ride; {@link #canMoveTo} lists every allowed move. */
public enum RideStatus {
    MATCHING("looking for a driver"),
    ACCEPTED("waiting for its driver"),
    ARRIVED("at the pickup"),
    IN_PROGRESS("in progress"),
    COMPLETED("completed"),
    CANCELLED("cancelled"),
    UNMATCHED("closed without a driver");

    private final String label;

    RideStatus(String label) {
        this.label = label;
    }

    public String label() {
        return label;
    }

    public boolean isActive() {
        return this == MATCHING || this == ACCEPTED || this == ARRIVED || this == IN_PROGRESS;
    }

    public boolean canMoveTo(RideStatus next) {
        return switch (this) {
            case MATCHING -> next == ACCEPTED || next == CANCELLED || next == UNMATCHED;
            // back to MATCHING when the driver cancels before pickup
            case ACCEPTED -> next == ARRIVED || next == CANCELLED || next == MATCHING;
            case ARRIVED -> next == IN_PROGRESS || next == CANCELLED || next == MATCHING;
            case IN_PROGRESS -> next == COMPLETED;
            case COMPLETED, CANCELLED, UNMATCHED -> false;
        };
    }
}
