package com.lld.shoppingcart.model;

import java.util.Objects;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/** A signed-in shopper. Their first order is claimed atomically, so two checkouts cannot both be "first". */
public final class Customer {

    private final String id;
    private final String name;
    private final AtomicReference<String> firstOrderId = new AtomicReference<>();
    private final AtomicInteger ordersPlaced = new AtomicInteger();

    public Customer(String id, String name) {
        this.id = id;
        this.name = name;
    }

    /** True if this order is the customer's first: no other order has claimed that place. */
    public boolean claimFirstOrder(String orderId) {
        return firstOrderId.compareAndSet(null, orderId) || orderId.equals(firstOrderId.get());
    }

    /**
     * Gives the claim back when the checkout that made it fails. {@code compareAndSet} compares references, so
     * the stored value is read and compared by value first, then swapped from exactly that reference.
     */
    public void releaseFirstOrder(String orderId) {
        String current = firstOrderId.get();
        if (orderId.equals(current)) {
            firstOrderId.compareAndSet(current, null);
        }
    }

    public boolean hasOrdered() {
        return firstOrderId.get() != null || ordersPlaced.get() > 0;
    }

    public void orderPlaced() {
        ordersPlaced.incrementAndGet();
    }

    public int ordersPlaced() {
        return ordersPlaced.get();
    }

    public String id() {
        return id;
    }

    public String name() {
        return name;
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof Customer customer && customer.id.equals(id);
    }

    @Override
    public int hashCode() {
        return Objects.hash(id);
    }

    @Override
    public String toString() {
        return name;
    }
}
