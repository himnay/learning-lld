package com.lld.bookstore.order;

/** Where an order line stands, as the customer sees it. */
public enum LineStatus {
    /** Not released yet; charged on release day at the lowest price since the order. */
    PREORDERED,
    /** The card is being charged right now. */
    CHARGING,
    /** Paid; waiting in line for copies to arrive. */
    BACKORDERED,
    /** Paid; copies set aside. */
    READY_TO_SHIP,
    SHIPPED,
    /** In the customer's hands, or for an e-book in their library. */
    DELIVERED,
    CANCELLED,
    /** An e-book returned within its return window. */
    REFUNDED
}
