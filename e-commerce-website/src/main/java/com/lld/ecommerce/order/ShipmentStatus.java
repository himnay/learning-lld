package com.lld.ecommerce.order;

/** Where a parcel is. Items can be cancelled only while their parcel is still pending. */
public enum ShipmentStatus {
    PENDING, PICKING, SHIPPED, DELIVERED, CANCELLED;

    public String label() {
        return name().toLowerCase();
    }
}
