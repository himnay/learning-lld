package com.lld.parkinglot.exception;

/** Base type for all business-rule violations in the lot. */
public class ParkingException extends RuntimeException {

    public ParkingException(String message) {
        super(message);
    }
}
