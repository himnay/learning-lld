package com.lld.hotel.pricing;

import com.lld.hotel.model.Money;

/** A discount on every night of stays of at least {@code minNights}. */
public record LongStayRule(int minNights, int percentOff) implements PricingRule {

    @Override
    public Money apply(NightContext night, Money rate) {
        return night.stayNights() >= minNights ? rate.adjustedBy(-percentOff) : rate;
    }
}
