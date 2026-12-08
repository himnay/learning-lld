package com.lld.ridesharing.payment;

import com.lld.ridesharing.RideSharingException;

public class PaymentDeclinedException extends RideSharingException {

    public PaymentDeclinedException() {
        super("Your card was declined; please use another card");
    }
}
