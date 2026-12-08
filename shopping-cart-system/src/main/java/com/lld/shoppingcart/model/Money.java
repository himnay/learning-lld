package com.lld.shoppingcart.model;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.stream.IntStream;

/** An amount in cents of the shop's one currency. Exact: no floating point anywhere near money. */
public record Money(long cents) implements Comparable<Money> {

    public static final Money ZERO = new Money(0);

    public static Money of(String amount) {
        return new Money(new BigDecimal(amount).movePointRight(2).setScale(0, RoundingMode.UNNECESSARY).longValueExact());
    }

    public static Money cents(long cents) {
        return new Money(cents);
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

    /** This amount times {@code percent} / 100, rounded half up to the cent. */
    public Money percent(BigDecimal percent) {
        return new Money(BigDecimal.valueOf(cents).multiply(percent)
                .divide(BigDecimal.valueOf(100), 0, RoundingMode.HALF_UP).longValueExact());
    }

    public Money percent(long percent) {
        return percent(BigDecimal.valueOf(percent));
    }

    /**
     * Splits this amount in proportion to {@code weights} so that the parts add up exactly: each part is rounded
     * down, and the cents left over go to the parts with the largest remainders (ties to the earlier part).
     * Zero weights get nothing, unless every weight is zero, when the split is even.
     */
    public List<Money> allocate(List<Money> weights) {
        if (weights.isEmpty()) {
            throw new IllegalArgumentException("Nothing to allocate to");
        }
        long total = weights.stream().mapToLong(Money::cents).sum();
        List<Long> shares = total == 0
                ? weights.stream().map(weight -> 1L).toList()
                : weights.stream().map(Money::cents).toList();
        long shareTotal = shares.stream().mapToLong(Long::longValue).sum();
        long[] parts = new long[shares.size()];
        long[] remainders = new long[shares.size()];
        long given = 0;
        for (int i = 0; i < parts.length; i++) {
            BigDecimal exact = BigDecimal.valueOf(cents).multiply(BigDecimal.valueOf(shares.get(i)));
            BigDecimal[] division = exact.divideAndRemainder(BigDecimal.valueOf(shareTotal));
            parts[i] = division[0].longValueExact();
            remainders[i] = division[1].longValueExact();
            given += parts[i];
        }
        long left = cents - given;
        List<Integer> order = IntStream.range(0, parts.length).boxed()
                .sorted(Comparator.comparingLong((Integer i) -> remainders[i]).reversed().thenComparing(i -> i))
                .toList();
        for (int k = 0; k < left; k++) {
            parts[order.get(k)]++;
        }
        List<Money> result = new ArrayList<>(parts.length);
        for (long part : parts) {
            result.add(new Money(part));
        }
        return result;
    }

    public static Money min(Money a, Money b) {
        return a.compareTo(b) <= 0 ? a : b;
    }

    public static Money max(Money a, Money b) {
        return a.compareTo(b) >= 0 ? a : b;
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

    public boolean isLessThan(Money other) {
        return compareTo(other) < 0;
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
