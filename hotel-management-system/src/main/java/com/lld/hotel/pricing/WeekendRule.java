package com.lld.hotel.pricing;

import com.lld.hotel.model.Money;

import java.time.DayOfWeek;
import java.util.Set;

/** A percentage on the nights of the given weekdays (a Friday night is the night starting on Friday). */
public record WeekendRule(Set<DayOfWeek> nights, int percent) implements PricingRule {

    public WeekendRule {
        nights = Set.copyOf(nights);
    }

    @Override
    public Money apply(NightContext night, Money rate) {
        return nights.contains(night.night().getDayOfWeek()) ? rate.adjustedBy(percent) : rate;
    }
}
