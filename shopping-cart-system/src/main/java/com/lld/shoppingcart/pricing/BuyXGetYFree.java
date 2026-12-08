package com.lld.shoppingcart.pricing;

import com.lld.shoppingcart.model.Money;

import java.util.Comparator;
import java.util.List;

/**
 * Buy {@code buy}, get {@code free} free, across a category: units are sorted from dearest to cheapest and cut
 * into groups of {@code buy + free}; the cheapest {@code free} units of each full group are free. Every unit of a
 * full group is taken, so the paid units of a deal do not also get another offer; units left over stay available.
 */
public record BuyXGetYFree(String label, String category, int buy, int free) implements ItemPromotion {

    public BuyXGetYFree {
        if (buy < 1 || free < 1) {
            throw new IllegalArgumentException("buy and free must be at least 1");
        }
    }

    @Override
    public Money apply(List<Unit> units) {
        List<Unit> eligible = units.stream()
                .filter(unit -> unit.isAvailable() && unit.category().equals(category))
                .sorted(Comparator.comparing(Unit::price).reversed().thenComparingInt(Unit::line))
                .toList();
        int group = buy + free;
        Money total = Money.ZERO;
        for (int start = 0; start + group <= eligible.size(); start += group) {
            for (int i = 0; i < group; i++) {
                Unit unit = eligible.get(start + i);
                boolean isFree = i >= buy;
                unit.take(label, isFree ? unit.price() : Money.ZERO);
                if (isFree) {
                    total = total.plus(unit.price());
                }
            }
        }
        return total;
    }
}
