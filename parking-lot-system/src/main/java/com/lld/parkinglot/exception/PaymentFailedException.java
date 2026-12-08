package com.lld.parkinglot.exception;

public final class PaymentFailedException extends ParkingException {

    public PaymentFailedException(String ticketId, String reason) {
        super("Payment failed for ticket " + ticketId + ": " + reason);
    }
}
