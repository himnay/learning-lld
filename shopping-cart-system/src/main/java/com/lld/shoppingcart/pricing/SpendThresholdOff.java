package com.lld.shoppingcart.pricing;

import com.lld.shoppingcart.model.Money;

import java.util.Comparator;
import java.util.List;

/** "Spend 100, save 5; spend 200, save 15": the highest tier the items' total reaches. */
public record SpendThresholdOff(String label, List<Tier> tiers) implements OrderPromotion {

    public record Tier(Money minimumSpend, Money off) {
    }

    public SpendThresholdOff {
        tiers = tiers.stream().sorted(Comparator.comparing(Tier::minimumSpend)).toList();
    }

    @Override
    public Money discountOn(Money itemsTotal) {
        Money off = Money.ZERO;
        for (Tier tier : tiers) {
            if (itemsTotal.compareTo(tier.minimumSpend()) >= 0) {
                off = tier.off();
            }
        }
        return Money.min(off, itemsTotal);
    }
}
