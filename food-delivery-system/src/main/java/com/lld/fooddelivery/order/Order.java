package com.lld.fooddelivery.order;

import com.lld.fooddelivery.FoodDeliveryException;
import com.lld.fooddelivery.geo.GeoPoint;
import com.lld.fooddelivery.model.Money;
import com.lld.fooddelivery.model.OrderLine;
import com.lld.fooddelivery.pricing.PriceBreakdown;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.locks.ReentrantLock;

/**
 * An order. What was bought and its price never change after placement. The moving parts (status,
 * partner, money taken and refunded) change only while {@link #lock} is held; they are volatile so
 * reads without the lock still see the latest value.
 */
public final class Order {

    private final String id;
    private final String customerId;
    private final String restaurantId;
    private final List<OrderLine> lines;
    private final PriceBreakdown price;
    private final GeoPoint pickup;
    private final GeoPoint dropoff;
    private final String couponCode;
    private final String authorizationId;
    private final Instant placedAt;
    private final ReentrantLock lock = new ReentrantLock();
    private final List<StatusChange> history = new ArrayList<>();
    private final Map<String, Integer> refundedQuantities = new HashMap<>();
    private volatile OrderStatus status = OrderStatus.PLACED;
    private volatile String partnerId;
    private volatile Instant readyAt;
    private volatile Instant deliveredAt;
    private volatile Money charged = Money.ZERO;
    private volatile Money refunded = Money.ZERO;
    private volatile boolean rated;
    private volatile long version = 1;

    public Order(String id, Quote quote, GeoPoint pickup, String authorizationId, Instant placedAt) {
        this.id = id;
        this.customerId = quote.customerId();
        this.restaurantId = quote.restaurantId();
        this.lines = quote.lines();
        this.price = quote.price();
        this.pickup = pickup;
        this.dropoff = quote.dropoff();
        this.couponCode = quote.couponCode();
        this.authorizationId = authorizationId;
        this.placedAt = placedAt;
        history.add(new StatusChange(OrderStatus.PLACED, placedAt, customerId, "order placed"));
    }

    public String id() {
        return id;
    }

    public String customerId() {
        return customerId;
    }

    public String restaurantId() {
        return restaurantId;
    }

    public List<OrderLine> lines() {
        return lines;
    }

    public PriceBreakdown price() {
        return price;
    }

    public GeoPoint pickup() {
        return pickup;
    }

    public GeoPoint dropoff() {
        return dropoff;
    }

    public String couponCode() {
        return couponCode;
    }

    public String authorizationId() {
        return authorizationId;
    }

    public Instant placedAt() {
        return placedAt;
    }

    public OrderStatus status() {
        return status;
    }

    public String partnerId() {
        return partnerId;
    }

    public Instant readyAt() {
        return readyAt;
    }

    public Instant deliveredAt() {
        return deliveredAt;
    }

    public Money charged() {
        return charged;
    }

    public Money refunded() {
        return refunded;
    }

    public boolean isRated() {
        return rated;
    }

    public long version() {
        return version;
    }

    public List<StatusChange> history() {
        lock.lock();
        try {
            return List.copyOf(history);
        } finally {
            lock.unlock();
        }
    }

    public OrderLine line(String itemId) {
        return lines.stream().filter(l -> l.itemId().equals(itemId)).findFirst()
                .orElseThrow(() -> new FoodDeliveryException("Item " + itemId + " was not part of order " + id));
    }

    // ---- changes: callers hold the lock ----------------------------------------------------------------

    public ReentrantLock lock() {
        return lock;
    }

    public void moveTo(OrderStatus next, Instant at, String by, String note) {
        requireLocked();
        if (!status.canMoveTo(next)) {
            throw new FoodDeliveryException("Order " + id + " is " + status.label() + " and cannot become " + next.label());
        }
        status = next;
        version++;
        history.add(new StatusChange(next, at, by, note));
    }

    public void assignPartner(String partner) {
        requireLocked();
        partnerId = partner;
        version++;
    }

    public void setReadyAt(Instant at) {
        requireLocked();
        readyAt = at;
    }

    public void setDeliveredAt(Instant at) {
        requireLocked();
        deliveredAt = at;
    }

    public void setCharged(Money amount) {
        requireLocked();
        charged = amount;
    }

    public int refundedQuantity(String itemId) {
        requireLocked();
        return refundedQuantities.getOrDefault(itemId, 0);
    }

    public void recordRefund(Money amount, Map<String, Integer> quantities) {
        requireLocked();
        refunded = refunded.plus(amount);
        quantities.forEach((item, qty) -> refundedQuantities.merge(item, qty, Integer::sum));
    }

    public void markRated() {
        requireLocked();
        rated = true;
    }

    public OrderEvent event(String note, Instant at) {
        return new OrderEvent(id, version, customerId, restaurantId, status, partnerId, note, at);
    }

    private void requireLocked() {
        if (!lock.isHeldByCurrentThread()) {
            throw new IllegalStateException("Order " + id + " must be locked to change it");
        }
    }
}
