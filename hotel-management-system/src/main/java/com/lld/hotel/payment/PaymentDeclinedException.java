package com.lld.hotel.payment;

import com.lld.hotel.HotelException;

public class PaymentDeclinedException extends HotelException {

    public PaymentDeclinedException() {
        super("Your card was declined; please use another card");
    }
}
