package com.lld.atm.model;

import java.math.BigDecimal;

/**
 * An amount in cents. Signed, because a system correction (reversing a transfer) may take an account below
 * zero; customer-initiated debits never do.
 */
public record Money(long cents) implements Comparable<Money> {

    public static final Money ZERO = new Money(0);

    public static Money of(String amount) {
        BigDecimal value = new BigDecimal(amount);
        if (value.scale() > 2) {
            throw new IllegalArgumentException("Money has at most two decimals: " + amount);
        }
        return new Money(value.movePointRight(2).longValueExact());
    }

    public static Money ofUnits(long units) {
        return new Money(Math.multiplyExact(units, 100));
    }

    public Money plus(Money other) {
        return new Money(Math.addExact(cents, other.cents));
    }

    public Money minus(Money other) {
        return new Money(Math.subtractExact(cents, other.cents));
    }

    public Money negate() {
        return new Money(Math.negateExact(cents));
    }

    public boolean isZero() {
        return cents == 0;
    }

    public boolean isPositive() {
        return cents > 0;
    }

    public boolean isNegative() {
        return cents < 0;
    }

    public boolean isGreaterThan(Money other) {
        return cents > other.cents;
    }

    public boolean isLessThan(Money other) {
        return cents < other.cents;
    }

    /** True for amounts without cents, the only ones notes can pay out. */
    public boolean isWholeUnits() {
        return cents % 100 == 0;
    }

    public long units() {
        if (!isWholeUnits()) {
            throw new IllegalStateException(this + " is not a whole amount");
        }
        return cents / 100;
    }

    @Override
    public int compareTo(Money other) {
        return Long.compare(cents, other.cents);
    }

    @Override
    public String toString() {
        long abs = Math.abs(cents);
        return (cents < 0 ? "-" : "") + abs / 100 + "." + String.format("%02d", abs % 100);
    }
}
