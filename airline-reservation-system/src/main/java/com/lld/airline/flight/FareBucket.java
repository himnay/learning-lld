package com.lld.airline.flight;

import com.lld.airline.model.Cabin;
import com.lld.airline.model.Money;

import java.time.Duration;
import java.time.Instant;

/**
 * A fare class (booking class) such as Q: the adult fare for one flight, its booking limit as a share of the cabin's
 * sellable seats, whether it is refundable, and how long before departure it stops being sold (advance purchase).
 */
public record FareBucket(char code, Cabin cabin, Money price, int limitPercent, boolean refundable,
                         Duration advancePurchase) {

    public FareBucket {
        if (code < 'A' || code > 'Z') {
            throw new IllegalArgumentException("A fare class is one capital letter");
        }
        if (limitPercent < 1 || limitPercent > 100) {
            throw new IllegalArgumentException("A booking limit is 1 to 100 percent of the cabin");
        }
        if (!price.isPositive()) {
            throw new IllegalArgumentException("A fare must cost something");
        }
        if (advancePurchase.isNegative()) {
            throw new IllegalArgumentException("Advance purchase cannot be negative");
        }
    }

    /** Whether this fare can still be bought for a flight leaving at {@code departure}. */
    public boolean onSale(Instant now, Instant departure) {
        return !now.isAfter(departure.minus(advancePurchase));
    }
}
