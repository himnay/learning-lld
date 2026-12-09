package com.lld.ecommerce.order;

import com.lld.ecommerce.inventory.ReservationView;
import com.lld.ecommerce.model.Location;
import com.lld.ecommerce.model.Money;

import java.util.List;

/** Everything a confirmed checkout hands to the order service, including the committed reservation. */
public record NewOrder(String checkoutId, String customerId, Location shipTo, List<PricedLine> lines, Money shippingFee,
                       String authorizationId, Money authorized, ReservationView reservation) {

    public NewOrder {
        lines = List.copyOf(lines);
    }
}
