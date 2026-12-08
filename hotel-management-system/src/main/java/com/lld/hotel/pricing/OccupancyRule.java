package com.lld.hotel.pricing;

import com.lld.hotel.model.Money;

import java.util.Comparator;
import java.util.List;

/** Demand pricing: the highest step whose occupancy threshold the night has reached applies. */
public record OccupancyRule(List<Step> steps) implements PricingRule {

    /** From {@code occupancyPercent}% sold, add {@code percent}%. */
    public record Step(int occupancyPercent, int percent) { }

    public OccupancyRule {
        steps = steps.stream().sorted(Comparator.comparingInt(Step::occupancyPercent).reversed()).toList();
    }

    @Override
    public Money apply(NightContext night, Money rate) {
        return steps.stream()
                .filter(step -> night.occupancy() * 100 >= step.occupancyPercent())
                .findFirst()
                .map(step -> rate.adjustedBy(step.percent()))
                .orElse(rate);
    }
}
