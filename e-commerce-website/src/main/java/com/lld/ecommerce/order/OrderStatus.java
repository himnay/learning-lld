package com.lld.ecommerce.order;

/** An order's status, derived from its parcels every time rather than stored, so it can never disagree with them. */
public enum OrderStatus {
    CONFIRMED, PARTIALLY_SHIPPED, SHIPPED, DELIVERED, CANCELLED;

    public String label() {
        return name().toLowerCase().replace('_', ' ');
    }
}
