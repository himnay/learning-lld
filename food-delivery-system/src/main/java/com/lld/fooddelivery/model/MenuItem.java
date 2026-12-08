package com.lld.fooddelivery.model;

import java.util.OptionalInt;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * A dish. Price and availability can change at any time (quotes keep their own snapshot). An optional
 * daily stock ("only 20 portions today") is reserved with compare-and-set when an order is placed and
 * released if the order is cancelled before cooking or rejected.
 */
public final class MenuItem {

    private final String id;
    private final String restaurantId;
    private final String name;
    private volatile Money price;
    private volatile boolean available = true;
    private final AtomicInteger stock; // null = unlimited

    public MenuItem(String id, String restaurantId, String name, Money price, Integer dailyStock) {
        if (name == null || name.isBlank() || !price.isPositive()) {
            throw new IllegalArgumentException("A menu item needs a name and a positive price");
        }
        if (dailyStock != null && dailyStock < 0) {
            throw new IllegalArgumentException("Stock cannot be negative");
        }
        this.id = id;
        this.restaurantId = restaurantId;
        this.name = name;
        this.price = price;
        this.stock = dailyStock == null ? null : new AtomicInteger(dailyStock);
    }

    public String id() {
        return id;
    }

    public String restaurantId() {
        return restaurantId;
    }

    public String name() {
        return name;
    }

    public Money price() {
        return price;
    }

    public void changePrice(Money newPrice) {
        if (!newPrice.isPositive()) {
            throw new IllegalArgumentException("Price must be positive");
        }
        price = newPrice;
    }

    public boolean isAvailable() {
        return available;
    }

    public void setAvailable(boolean available) {
        this.available = available;
    }

    public OptionalInt stockLeft() {
        return stock == null ? OptionalInt.empty() : OptionalInt.of(stock.get());
    }

    public boolean hasStockFor(int quantity) {
        return stock == null || stock.get() >= quantity;
    }

    /** Takes {@code quantity} portions if that many are left; never oversells under concurrency. */
    public boolean tryReserve(int quantity) {
        if (stock == null) {
            return true;
        }
        while (true) {
            int left = stock.get();
            if (left < quantity) {
                return false;
            }
            if (stock.compareAndSet(left, left - quantity)) {
                return true;
            }
        }
    }

    public void release(int quantity) {
        if (stock != null) {
            stock.addAndGet(quantity);
        }
    }
}
