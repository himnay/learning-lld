package com.lld.movieticket.exception;

public final class BookingExpiredException extends BookingException {

    public BookingExpiredException(String bookingId) {
        super("Hold for booking " + bookingId + " has expired; please select seats again");
    }
}
