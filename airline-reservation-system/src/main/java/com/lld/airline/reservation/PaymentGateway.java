package com.lld.airline.reservation;

import com.lld.airline.model.Money;

/** The payment provider. Both calls are idempotent per key: a retry returns the first answer and moves no money. */
public interface PaymentGateway {

    PaymentResult charge(String key, Money amount);

    void refund(String key, Money amount);
}
