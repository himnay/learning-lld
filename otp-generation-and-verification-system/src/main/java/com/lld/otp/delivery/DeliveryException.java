package com.lld.otp.delivery;

/** A provider could not take a message. */
public class DeliveryException extends RuntimeException {

    public DeliveryException(String message) {
        super(message);
    }
}
