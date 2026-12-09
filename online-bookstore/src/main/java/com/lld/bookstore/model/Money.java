package com.lld.bookstore.model;

import java.math.BigDecimal;
import java.math.RoundingMode;

/** An amount in cents of the store's one currency. Exact: no floating point near money. */
public record Money(long cents) implements Comparable<Money> {

    public static final Money ZERO = new Money(0);

    /** Parses "24.99"; refuses fractions of a cent rather than rounding them away. */
    public static Money of(String amount) {
        return new Money(new BigDecimal(amount).movePointRight(2).setScale(0, RoundingMode.UNNECESSARY).longValueExact());
    }

    public Money plus(Money other) {
        return new Money(Math.addExact(cents, other.cents));
    }

    public Money minus(Money other) {
        return new Money(Math.subtractExact(cents, other.cents));
    }

    public Money times(long quantity) {
        return new Money(Math.multiplyExact(cents, quantity));
    }

    public boolean isPositive() {
        return cents > 0;
    }

    public static Money min(Money a, Money b) {
        return a.compareTo(b) <= 0 ? a : b;
    }

    @Override
    public int compareTo(Money other) {
        return Long.compare(cents, other.cents);
    }

    @Override
    public String toString() {
        return (cents < 0 ? "-" : "") + "%,d.%02d".formatted(Math.abs(cents) / 100, Math.abs(cents) % 100);
    }
}
