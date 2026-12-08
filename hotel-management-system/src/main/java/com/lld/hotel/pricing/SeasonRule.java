package com.lld.hotel.pricing;

import com.lld.hotel.model.Money;

import java.time.MonthDay;

/** A percentage on nights within a yearly window; a window like Dec 20 - Jan 5 wraps over the new year. */
public record SeasonRule(MonthDay from, MonthDay to, int percent) implements PricingRule {

    @Override
    public Money apply(NightContext night, Money rate) {
        return contains(MonthDay.from(night.night())) ? rate.adjustedBy(percent) : rate;
    }

    boolean contains(MonthDay day) {
        return from.isAfter(to)
                ? !day.isBefore(from) || !day.isAfter(to)
                : !day.isBefore(from) && !day.isAfter(to);
    }
}
