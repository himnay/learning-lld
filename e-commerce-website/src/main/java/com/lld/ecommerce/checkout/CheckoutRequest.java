package com.lld.ecommerce.checkout;

import com.lld.ecommerce.model.Location;

import java.util.List;
import java.util.Objects;

/**
 * "Place my order". {@code checkoutId} is the idempotency key the app generates once per press of the button and
 * resends on every retry. {@code claimId}, if any, is a flash-sale claim that adds one unit at the sale price.
 */
public record CheckoutRequest(String checkoutId, String customerId, List<CartLine> lines, Location shipTo, String claimId) {

    public CheckoutRequest {
        Objects.requireNonNull(customerId, "customerId");
        Objects.requireNonNull(shipTo, "shipTo");
        lines = List.copyOf(lines);
    }

    public CheckoutRequest(String checkoutId, String customerId, List<CartLine> lines, Location shipTo) {
        this(checkoutId, customerId, lines, shipTo, null);
    }
}
