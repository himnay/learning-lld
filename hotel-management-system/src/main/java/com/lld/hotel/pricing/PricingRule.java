package com.lld.hotel.pricing;

import com.lld.hotel.model.Money;

/** One step of the pricing pipeline: adjusts a night's rate. Rules run in order, each on the previous result. */
@FunctionalInterface
public interface PricingRule {

    Money apply(NightContext night, Money rate);
}
