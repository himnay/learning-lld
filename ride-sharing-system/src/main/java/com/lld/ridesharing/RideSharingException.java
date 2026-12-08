package com.lld.ridesharing;

/** A request the platform refuses; the message is meant for the rider or the driver. */
public class RideSharingException extends RuntimeException {

    public RideSharingException(String message) {
        super(message);
    }
}
