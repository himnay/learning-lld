package com.lld.splitwise.model;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.stream.IntStream;

/**
 * Money as a whole number of cents. Integer arithmetic means no floating-point drift, and
 * {@link #allocate} guarantees that the parts of a split always add up to the exact total.
 */
public record Money(long cents) implements Comparable<Money> {

    public static final Money ZERO = new Money(0);

    /** Parses "12.5" or "12.50". More than two decimals is rejected rather than silently rounded. */
    public static Money of(String amount) {
        return of(new BigDecimal(amount));
    }

    public static Money of(BigDecimal amount) {
        if (amount.stripTrailingZeros().scale() > 2) {
            throw new IllegalArgumentException("At most 2 decimal places: " + amount);
        }
        return new Money(amount.movePointRight(2).longValueExact());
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

    public Money negate() {
        return new Money(Math.negateExact(cents));
    }

    public Money abs() {
        return cents < 0 ? negate() : this;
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

    public boolean isNegative() {
        return cents < 0;
    }

    /**
     * Splits this (non-negative) amount by weights using the largest-remainder method, with exact
     * integer arithmetic: every part is floor(total * w / sum(w)), then the leftover cents go to the
     * parts with the largest remainders (ties: earlier index). Parts always sum to this amount.
     */
    public List<Money> allocate(List<BigDecimal> weights) {
        if (weights.isEmpty()) {
            throw new IllegalArgumentException("No weights");
        }
        if (cents < 0) {
            throw new IllegalArgumentException("Cannot allocate a negative amount");
        }
        int scale = Math.max(0, weights.stream().mapToInt(BigDecimal::scale).max().orElse(0));
        List<BigInteger> scaled = weights.stream().map(w -> {
            if (w.signum() < 0) {
                throw new IllegalArgumentException("Negative weight " + w);
            }
            return w.movePointRight(scale).toBigIntegerExact();
        }).toList();
        BigInteger total = scaled.stream().reduce(BigInteger.ZERO, BigInteger::add);
        if (total.signum() == 0) {
            throw new IllegalArgumentException("Weights sum to zero");
        }
        BigInteger amount = BigInteger.valueOf(cents);
        long[] parts = new long[scaled.size()];
        BigInteger[] remainders = new BigInteger[scaled.size()];
        long allocated = 0;
        for (int i = 0; i < scaled.size(); i++) {
            BigInteger[] qr = amount.multiply(scaled.get(i)).divideAndRemainder(total);
            parts[i] = qr[0].longValueExact();
            remainders[i] = qr[1];
            allocated += parts[i];
        }
        List<Integer> byRemainder = new ArrayList<>(IntStream.range(0, parts.length).boxed().toList());
        byRemainder.sort(Comparator.comparing((Integer i) -> remainders[i], Collections.reverseOrder())
                .thenComparing(i -> i));
        for (int k = 0; k < cents - allocated; k++) {
            parts[byRemainder.get(k)]++;
        }
        return IntStream.range(0, parts.length).mapToObj(i -> new Money(parts[i])).toList();
    }

    /** Equal split: parts differ by at most one cent. */
    public List<Money> allocateEqually(int parts) {
        return allocate(Collections.nCopies(parts, BigDecimal.ONE));
    }

    public BigDecimal toBigDecimal() {
        return BigDecimal.valueOf(cents, 2);
    }

    @Override
    public int compareTo(Money other) {
        return Long.compare(cents, other.cents);
    }

    @Override
    public String toString() {
        return toBigDecimal().toPlainString();
    }
}
