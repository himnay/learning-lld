package com.lld.movieticket.exception;

public final class PaymentFailedException extends BookingException {

    public PaymentFailedException(String bookingId, String reason) {
        super("Payment failed for booking " + bookingId + ": " + reason);
    }
}
