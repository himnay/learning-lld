package com.lld.fooddelivery.model;

import java.math.BigDecimal;
import java.math.RoundingMode;

/**
 * A non-negative amount in whole cents. Integer arithmetic avoids floating-point drift; the only rounding
 * is in {@link #scaled} (half-up), where a business rule such as tax or a percentage asks for it.
 */
public record Money(long cents) implements Comparable<Money> {

    public static final Money ZERO = new Money(0);

    public Money {
        if (cents < 0) {
            throw new IllegalArgumentException("Money cannot be negative: " + cents + " cents");
        }
    }

    /** Parses "12.5" or "12.50"; more than two decimals is rejected instead of silently rounded. */
    public static Money of(String amount) {
        BigDecimal value = new BigDecimal(amount);
        if (value.stripTrailingZeros().scale() > 2) {
            throw new IllegalArgumentException("At most 2 decimal places: " + amount);
        }
        return new Money(value.movePointRight(2).longValueExact());
    }

    public static Money ofCents(long cents) {
        return new Money(cents);
    }

    public Money plus(Money other) {
        return new Money(Math.addExact(cents, other.cents));
    }

    public Money minus(Money other) {
        return new Money(Math.subtractExact(cents, other.cents));
    }

    public Money times(long factor) {
        return new Money(Math.multiplyExact(cents, factor));
    }

    /** {@code percent} percent of this amount: 5 gives 5%, 150 gives 1.5 times. Rounded half-up to the cent. */
    public Money percent(long percent) {
        return scaled(percent, 100);
    }

    /** This amount times {@code numerator / denominator}, rounded half-up to the cent. */
    public Money scaled(long numerator, long denominator) {
        if (denominator <= 0 || numerator < 0) {
            throw new IllegalArgumentException("Invalid ratio " + numerator + "/" + denominator);
        }
        return new Money(BigDecimal.valueOf(cents).multiply(BigDecimal.valueOf(numerator))
                .divide(BigDecimal.valueOf(denominator), 0, RoundingMode.HALF_UP).longValueExact());
    }

    public Money min(Money other) {
        return compareTo(other) <= 0 ? this : other;
    }

    public boolean isZero() {
        return cents == 0;
    }

    public boolean isPositive() {
        return cents > 0;
    }

    public boolean isGreaterThan(Money other) {
        return cents > other.cents;
    }

    public boolean isLessThan(Money other) {
        return cents < other.cents;
    }

    @Override
    public int compareTo(Money other) {
        return Long.compare(cents, other.cents);
    }

    @Override
    public String toString() {
        return BigDecimal.valueOf(cents, 2).toPlainString();
    }
}
