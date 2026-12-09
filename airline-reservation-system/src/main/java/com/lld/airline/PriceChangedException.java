package com.lld.airline;

import com.lld.airline.model.Money;

/** The fare moved between the quote and the booking; nothing was changed. The traveller can accept the new amount. */
public final class PriceChangedException extends ReservationException {

    private final Money newAmount;

    public PriceChangedException(Money newAmount) {
        super("The price changed: this now costs " + newAmount);
        this.newAmount = newAmount;
    }

    public Money newAmount() {
        return newAmount;
    }
}
