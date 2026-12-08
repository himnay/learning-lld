package com.lld.hotel.model;

import java.math.BigDecimal;
import java.math.RoundingMode;

/** An amount in cents. Signed: folio payments and refunds are negative entries. */
public record Money(long cents) implements Comparable<Money> {

    public static final Money ZERO = new Money(0);

    public static Money of(String amount) {
        BigDecimal value = new BigDecimal(amount);
        if (value.scale() > 2) {
            throw new IllegalArgumentException("Money has at most two decimals: " + amount);
        }
        return new Money(value.movePointRight(2).longValueExact());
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

    /** {@code percent}% of this amount, rounded half up to the cent. */
    public Money percent(int percent) {
        return new Money(BigDecimal.valueOf(cents).multiply(BigDecimal.valueOf(percent))
                .divide(BigDecimal.valueOf(100), 0, RoundingMode.HALF_UP).longValueExact());
    }

    /** This amount raised (positive) or lowered (negative) by {@code percent}%, rounded half up. */
    public Money adjustedBy(int percent) {
        return plus(percent(percent));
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
