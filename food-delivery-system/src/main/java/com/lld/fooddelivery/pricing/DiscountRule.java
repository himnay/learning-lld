package com.lld.fooddelivery.pricing;

import com.lld.fooddelivery.model.Money;

/** What a coupon takes off. Sealed, so pricing code handles every kind (checked by the compiler). */
public sealed interface DiscountRule {

    /** {@code percent}% off the food, never more than {@code cap}. */
    record PercentOff(int percent, Money cap) implements DiscountRule {
        public PercentOff {
            if (percent < 1 || percent > 100) {
                throw new IllegalArgumentException("Percent must be 1-100");
            }
        }
    }

    /** A fixed amount off the food (never more than the food costs). */
    record FlatOff(Money amount) implements DiscountRule { }

    /** The delivery fee is waived (surge included). */
    record FreeDelivery() implements DiscountRule { }
}
