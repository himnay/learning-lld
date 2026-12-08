package com.lld.fooddelivery.pricing;

import com.lld.fooddelivery.model.Money;

/** Every component of what the customer pays, so receipts, refunds and cancellation fees can be explained. */
public record PriceBreakdown(Money itemsSubtotal, Money itemDiscount, Money tax, Money deliveryFee,
                             Money deliveryDiscount, Money smallOrderFee, Money tip, int surgePercent) {

    /** Food after the coupon, plus tax: the part that pays the restaurant. */
    public Money foodTotal() {
        return itemsSubtotal.minus(itemDiscount).plus(tax);
    }

    public Money total() {
        return foodTotal().plus(deliveryFee.minus(deliveryDiscount)).plus(smallOrderFee).plus(tip);
    }
}
