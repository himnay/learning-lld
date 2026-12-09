package com.lld.bookstore.order;

import com.lld.bookstore.BookstoreException;
import com.lld.bookstore.model.Isbn;
import com.lld.bookstore.model.Money;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/**
 * A customer's order. Lines are added before the order is published and never after; their state changes under
 * this object's lock.
 */
public final class Order {

    private final String id;
    private final String customerId;
    private final String key;
    private final String fingerprint;
    private final Instant placedAt;
    final List<OrderLine> lines = new ArrayList<>();
    Money shipping = Money.ZERO;
    boolean shippingRefunded;
    String checkoutChargeId;
    Money checkoutCharged = Money.ZERO;
    volatile boolean placed;

    Order(String id, String customerId, String key, String fingerprint, Instant placedAt) {
        this.id = id;
        this.customerId = customerId;
        this.key = key;
        this.fingerprint = fingerprint;
        this.placedAt = placedAt;
    }

    public String id() {
        return id;
    }

    public String customerId() {
        return customerId;
    }

    public String key() {
        return key;
    }

    String fingerprint() {
        return fingerprint;
    }

    public Instant placedAt() {
        return placedAt;
    }

    public boolean isPlaced() {
        return placed;
    }

    public List<OrderLine> lines() {
        return List.copyOf(lines);
    }

    public OrderLine line(Isbn isbn) {
        return lines.stream().filter(l -> l.isbn().equals(isbn)).findFirst()
                .orElseThrow(() -> new BookstoreException("Order " + id + " has no edition " + isbn));
    }

    public Money shipping() {
        return shipping;
    }

    public boolean shippingRefunded() {
        return shippingRefunded;
    }

    /** What the checkout charge took: lines deliverable then, their tax, and shipping. */
    public Money checkoutCharged() {
        return checkoutCharged;
    }
}
