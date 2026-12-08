package com.lld.fooddelivery.order;

import com.lld.fooddelivery.FoodDeliveryException;
import com.lld.fooddelivery.model.Money;
import com.lld.fooddelivery.pricing.PriceBreakdown;

/**
 * What a customer pays to cancel, by how far the kitchen got: nothing before the restaurant accepts,
 * part of the food once it is cooking, all of the food once it is ready. Delivery fee and tip are never
 * charged because no delivery happened. After pickup an order cannot be cancelled.
 */
public record CancellationPolicy(int acceptedPercent, int readyPercent) {

    public static CancellationPolicy standard() {
        return new CancellationPolicy(50, 100);
    }

    public Money fee(OrderStatus status, PriceBreakdown price) {
        return switch (status) {
            case PLACED -> Money.ZERO;
            case ACCEPTED -> price.foodTotal().percent(acceptedPercent);
            case READY -> price.foodTotal().percent(readyPercent);
            case PICKED_UP, DELIVERED, CANCELLED, REJECTED -> throw new FoodDeliveryException(
                    "An order that is " + status.label() + " can no longer be cancelled");
        };
    }
}
