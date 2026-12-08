package com.lld.shoppingcart.pricing;

import com.lld.shoppingcart.model.Money;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/** {@code percent}% off every available unit in a category, rounded once per cart line. */
public record CategoryPercentOff(String label, String category, int percent) implements ItemPromotion {

    public CategoryPercentOff {
        if (percent < 1 || percent > 100) {
            throw new IllegalArgumentException("percent must be 1 to 100");
        }
    }

    @Override
    public Money apply(List<Unit> units) {
        Map<Integer, List<Unit>> byLine = units.stream()
                .filter(unit -> unit.isAvailable() && unit.category().equals(category))
                .collect(Collectors.groupingBy(Unit::line, LinkedHashMap::new, Collectors.toList()));
        Money total = Money.ZERO;
        for (List<Unit> group : byLine.values()) {
            List<Money> prices = group.stream().map(Unit::price).toList();
            Money discount = prices.stream().reduce(Money.ZERO, Money::plus).percent(percent);
            List<Money> parts = discount.allocate(prices);
            for (int i = 0; i < group.size(); i++) {
                group.get(i).take(label, parts.get(i));
            }
            total = total.plus(discount);
        }
        return total;
    }
}
