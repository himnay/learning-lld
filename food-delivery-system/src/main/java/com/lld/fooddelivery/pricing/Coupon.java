package com.lld.fooddelivery.pricing;

import com.lld.fooddelivery.model.Money;

import java.time.Instant;

/**
 * Coupon definition. Limits of 0 mean unlimited. {@code restaurantId} null means any restaurant.
 */
public record Coupon(String code, DiscountRule rule, Money minSubtotal, Instant validFrom, Instant validUntil,
                     boolean firstOrderOnly, String restaurantId, int perCustomerLimit, int totalLimit) {

    public Coupon {
        if (firstOrderOnly) {
            perCustomerLimit = 1; // counted when the order is placed, so two open checkouts cannot both use it
        }
    }

    public static Builder builder(String code, DiscountRule rule) {
        return new Builder(code, rule);
    }

    public static final class Builder {
        private final String code;
        private final DiscountRule rule;
        private Money minSubtotal = Money.ZERO;
        private Instant validFrom = Instant.MIN;
        private Instant validUntil = Instant.MAX;
        private boolean firstOrderOnly;
        private String restaurantId;
        private int perCustomerLimit;
        private int totalLimit;

        private Builder(String code, DiscountRule rule) {
            this.code = code;
            this.rule = rule;
        }

        public Builder minSubtotal(String amount) {
            minSubtotal = Money.of(amount);
            return this;
        }

        public Builder validBetween(Instant from, Instant until) {
            validFrom = from;
            validUntil = until;
            return this;
        }

        public Builder firstOrderOnly() {
            firstOrderOnly = true;
            return this;
        }

        public Builder onlyAt(String restaurant) {
            restaurantId = restaurant;
            return this;
        }

        public Builder perCustomerLimit(int limit) {
            perCustomerLimit = limit;
            return this;
        }

        public Builder totalLimit(int limit) {
            totalLimit = limit;
            return this;
        }

        public Coupon build() {
            return new Coupon(code, rule, minSubtotal, validFrom, validUntil, firstOrderOnly, restaurantId,
                    perCustomerLimit, totalLimit);
        }
    }
}
