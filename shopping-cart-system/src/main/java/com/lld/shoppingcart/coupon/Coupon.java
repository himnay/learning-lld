package com.lld.shoppingcart.coupon;

import com.lld.shoppingcart.model.Money;
import com.lld.shoppingcart.pricing.Promotion;

import java.time.Instant;
import java.util.Locale;

/**
 * A code that unlocks an offer, with its rules.
 *
 * @param perCustomerLimit uses per customer, 0 for no limit (any limit needs a signed-in customer)
 * @param totalLimit       uses in all, 0 for no limit
 * @param exclusive        "cannot be combined with other offers": no other coupon and no automatic offer
 */
public record Coupon(String code, Promotion promotion, Instant validFrom, Instant validUntil, Money minimumSpend,
                     int perCustomerLimit, int totalLimit, boolean firstOrderOnly, boolean exclusive) {

    public Coupon {
        code = normalise(code);
        if (!validFrom.isBefore(validUntil)) {
            throw new IllegalArgumentException("Coupon " + code + " ends before it starts");
        }
    }

    /** Codes are matched without case or surrounding spaces: " save10 " is SAVE10. */
    public static String normalise(String code) {
        return code.strip().toUpperCase(Locale.ROOT);
    }

    public static Builder builder(String code, Promotion promotion) {
        return new Builder(code, promotion);
    }

    public Promotion.Scope scope() {
        return promotion.scope();
    }

    public boolean hasStarted(Instant now) {
        return !now.isBefore(validFrom);
    }

    public boolean hasEnded(Instant now) {
        return !now.isBefore(validUntil);
    }

    public static final class Builder {

        private final String code;
        private final Promotion promotion;
        private Instant validFrom = Instant.MIN;
        private Instant validUntil = Instant.MAX;
        private Money minimumSpend = Money.ZERO;
        private int perCustomerLimit;
        private int totalLimit;
        private boolean firstOrderOnly;
        private boolean exclusive;

        private Builder(String code, Promotion promotion) {
            this.code = code;
            this.promotion = promotion;
        }

        public Builder validBetween(Instant from, Instant until) {
            this.validFrom = from;
            this.validUntil = until;
            return this;
        }

        public Builder minimumSpend(String amount) {
            this.minimumSpend = Money.of(amount);
            return this;
        }

        public Builder oncePerCustomer() {
            this.perCustomerLimit = 1;
            return this;
        }

        public Builder totalUses(int limit) {
            this.totalLimit = limit;
            return this;
        }

        public Builder firstOrderOnly() {
            this.firstOrderOnly = true;
            return this;
        }

        public Builder exclusive() {
            this.exclusive = true;
            return this;
        }

        public Coupon build() {
            return new Coupon(code, promotion, validFrom, validUntil, minimumSpend, perCustomerLimit, totalLimit,
                    firstOrderOnly, exclusive);
        }
    }
}
