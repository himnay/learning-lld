package com.lld.fooddelivery.pricing;

import com.lld.fooddelivery.model.Money;

/**
 * Order of operations: discounts come off the food subtotal first, tax is charged on the discounted
 * food, then delivery (minus any delivery discount), the small-order fee and the tip are added.
 */
public final class PriceCalculator {

    private final DeliveryFeePolicy fees;
    private final int taxPercent;

    public PriceCalculator(DeliveryFeePolicy fees, int taxPercent) {
        this.fees = fees;
        this.taxPercent = taxPercent;
    }

    public PriceBreakdown price(Money subtotal, Money deliveryFee, int surgePercent, Discount discount, Money tip) {
        Money itemDiscount = discount.items().min(subtotal);
        Money deliveryDiscount = discount.delivery().min(deliveryFee);
        Money tax = subtotal.minus(itemDiscount).percent(taxPercent);
        return new PriceBreakdown(subtotal, itemDiscount, tax, deliveryFee, deliveryDiscount,
                fees.smallOrderFee(subtotal), tip, surgePercent);
    }
}
