package com.lld.airline;

/** A request the airline refuses, with a reason written for the traveller. */
public class ReservationException extends RuntimeException {

    public ReservationException(String message) {
        super(message);
    }
}
