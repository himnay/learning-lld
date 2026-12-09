package com.lld.ecommerce.order;

/** A return: asked for, then received at the warehouse, then refunded. */
public enum ReturnStatus {
    REQUESTED, RECEIVED, REFUNDED;

    public String label() {
        return name().toLowerCase();
    }
}
