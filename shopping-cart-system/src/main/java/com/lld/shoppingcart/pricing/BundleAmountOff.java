package com.lld.shoppingcart.pricing;

import com.lld.shoppingcart.model.Money;

import java.util.ArrayList;
import java.util.List;

/**
 * {@code off} for each complete set of {@code skus} (a SKU may appear more than once, as in "3 mugs for 25").
 * The discount is shared by the set's units in proportion to their prices, so a later return refunds fairly.
 */
public record BundleAmountOff(String label, List<String> skus, Money off) implements ItemPromotion {

    public BundleAmountOff {
        skus = List.copyOf(skus);
        if (skus.size() < 2) {
            throw new IllegalArgumentException("A bundle needs at least two units");
        }
    }

    @Override
    public Money apply(List<Unit> units) {
        Money total = Money.ZERO;
        while (true) {
            List<Unit> set = new ArrayList<>();
            for (String sku : skus) {
                Unit unit = units.stream()
                        .filter(u -> u.isAvailable() && u.sku().equals(sku) && !set.contains(u))
                        .findFirst().orElse(null);
                if (unit == null) {
                    return total;
                }
                set.add(unit);
            }
            List<Money> prices = set.stream().map(Unit::price).toList();
            Money discount = Money.min(off, prices.stream().reduce(Money.ZERO, Money::plus));
            List<Money> parts = discount.allocate(prices);
            for (int i = 0; i < set.size(); i++) {
                set.get(i).take(label, parts.get(i));
            }
            total = total.plus(discount);
        }
    }
}
