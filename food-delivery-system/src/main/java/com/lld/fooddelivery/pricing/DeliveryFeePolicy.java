package com.lld.fooddelivery.pricing;

import com.lld.fooddelivery.model.Money;

/**
 * Delivery fee by road distance: a base fee covers the first {@code includedKm}, each started extra km
 * costs {@code perExtraKm}, and the result is scaled by the surge percentage. Orders below
 * {@code smallOrderBelow} pay a small-order fee, because a partner's trip costs the same either way.
 */
public record DeliveryFeePolicy(Money baseFee, double includedKm, Money perExtraKm, Money smallOrderBelow,
                                Money smallOrderFee) {

    public static DeliveryFeePolicy standard() {
        return new DeliveryFeePolicy(Money.of("2.00"), 2.0, Money.of("0.50"), Money.of("10.00"), Money.of("1.50"));
    }

    public Money deliveryFee(double roadKm, int surgePercent) {
        long extraKm = (long) Math.ceil(Math.max(0, roadKm - includedKm) - 1e-9);
        return baseFee.plus(perExtraKm.times(extraKm)).percent(surgePercent);
    }

    public Money smallOrderFee(Money subtotal) {
        return subtotal.isLessThan(smallOrderBelow) ? smallOrderFee : Money.ZERO;
    }
}
