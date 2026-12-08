package com.lld.movieticket.exception;

public final class SeatUnavailableException extends BookingException {

    public SeatUnavailableException(String message) {
        super(message);
    }
}
