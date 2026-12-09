package com.lld.otp;

/** A request refused, with a message written for the person who made it. */
public class OtpException extends RuntimeException {

    public OtpException(String message) {
        super(message);
    }
}
