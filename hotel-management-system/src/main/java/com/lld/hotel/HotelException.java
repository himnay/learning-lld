package com.lld.hotel;

/** A request the hotel refuses; the message is meant for the guest or the front desk. */
public class HotelException extends RuntimeException {

    public HotelException(String message) {
        super(message);
    }
}
