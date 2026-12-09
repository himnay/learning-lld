package com.lld.airline.flight;

public enum FlightStatus {
    /** On sale, open for check-in in its window. */
    SCHEDULED,
    /** The gate has closed: the flight has left with whoever boarded. */
    CLOSED,
    /** The airline will not fly it. */
    CANCELLED
}
