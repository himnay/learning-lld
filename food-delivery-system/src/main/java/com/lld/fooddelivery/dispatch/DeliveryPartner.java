package com.lld.fooddelivery.dispatch;

import com.lld.fooddelivery.model.Rating;

import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

public final class DeliveryPartner {

    private final String id;
    private final String name;
    private final AtomicReference<PartnerState> state = new AtomicReference<>(PartnerState.offline());
    private final Rating rating = new Rating();
    private final AtomicInteger deliveries = new AtomicInteger();

    DeliveryPartner(String id, String name) {
        this.id = id;
        this.name = name;
    }

    public String id() {
        return id;
    }

    public String name() {
        return name;
    }

    public PartnerState state() {
        return state.get();
    }

    public PartnerStatus status() {
        return state.get().status();
    }

    public Rating rating() {
        return rating;
    }

    public int deliveries() {
        return deliveries.get();
    }

    /** Moves to {@code next} only if the state is still {@code expected} (the same snapshot). */
    boolean transition(PartnerState expected, PartnerState next) {
        return state.compareAndSet(expected, next);
    }

    void countDelivery() {
        deliveries.incrementAndGet();
    }
}
