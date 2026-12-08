package com.lld.hotel.pricing;

import com.lld.hotel.model.DateRange;
import com.lld.hotel.model.Money;
import com.lld.hotel.model.RoomType;

import java.time.LocalDate;
import java.util.List;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.function.ToDoubleFunction;

/**
 * Prices each night on its own, because one stay can mix weekday, weekend and peak nights: the base rate
 * runs through the rules in order, each adjusting the previous result, then the rate plan's discount applies
 * and tax is added. Adding a pricing idea means adding a rule, not editing the engine.
 */
public final class PricingEngine {

    private final List<PricingRule> rules;
    private final int taxPercent;

    public PricingEngine(List<PricingRule> rules, int taxPercent) {
        this.rules = List.copyOf(rules);
        this.taxPercent = taxPercent;
    }

    /** {@code occupancy} gives the share of the type already sold for a night (1.0 = full). */
    public Quote price(RoomType type, DateRange stay, RatePlan plan, ToDoubleFunction<LocalDate> occupancy) {
        SortedMap<LocalDate, Quote.Night> nights = new TreeMap<>();
        for (LocalDate night : stay.nights()) {
            NightContext context = new NightContext(type, night, occupancy.applyAsDouble(night), stay.nightCount());
            Money rate = type.baseRate();
            for (PricingRule rule : rules) {
                rate = rule.apply(context, rate);
            }
            rate = rate.adjustedBy(-plan.percentOff());
            nights.put(night, new Quote.Night(rate, rate.percent(taxPercent)));
        }
        return new Quote(type, stay, plan, nights);
    }
}
