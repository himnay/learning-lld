package com.lld.ecommerce.order;

import com.lld.ecommerce.model.Money;

import java.time.Instant;
import java.util.List;

/** An order as its customer and the warehouses see it. Totals are the order's own; money moved is tracked apart. */
public record OrderView(String id, String checkoutId, String customerId, OrderStatus status, List<LineView> lines,
                        List<ShipmentView> shipments, List<ReturnView> returns, Money subtotal, Money shippingFee,
                        Money total, String authorizationId, Money captured, Money refunded, Money unpaid,
                        Instant placedAt) {

    public OrderView {
        lines = List.copyOf(lines);
        shipments = List.copyOf(shipments);
        returns = List.copyOf(returns);
    }

    public LineView line(String sku) {
        return lines.stream().filter(line -> line.sku().equals(sku)).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("Order " + id + " has no " + sku));
    }

    /** The parcel sent from a warehouse. */
    public ShipmentView shipmentFrom(String warehouseId) {
        return shipments.stream().filter(s -> s.warehouseId().equals(warehouseId)).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("Order " + id + " has no parcel from " + warehouseId));
    }
}
