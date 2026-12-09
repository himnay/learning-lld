package com.lld.ecommerce.inventory;

/** Where a reservation is in its life. */
public enum ReservationStatus {
    /** Holding stock until it expires. */
    ACTIVE,
    /** Belongs to a placed order: holds stock until it ships or is cancelled, and never expires. */
    COMMITTED,
    /** Given back on purpose. */
    RELEASED,
    /** Given back by the sweeper because its time ran out. */
    EXPIRED;

    /** Whether it still holds stock. */
    public boolean holds() {
        return this == ACTIVE || this == COMMITTED;
    }

    public String label() {
        return name().toLowerCase();
    }
}
