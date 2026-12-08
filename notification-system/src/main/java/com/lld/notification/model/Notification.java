package com.lld.notification.model;

import java.time.Instant;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** One accepted request, fanned out into one delivery per (recipient, channel, address). */
public final class Notification {

    private final String id;
    private final NotificationRequest request;
    private final Instant createdAt;
    private final List<Delivery> deliveries;

    public Notification(String id, NotificationRequest request, Instant createdAt, List<Delivery> deliveries) {
        this.id = Objects.requireNonNull(id, "id");
        this.request = Objects.requireNonNull(request, "request");
        this.createdAt = Objects.requireNonNull(createdAt, "createdAt");
        this.deliveries = List.copyOf(deliveries);
    }

    public Map<DeliveryStatus, Long> statusCounts() {
        Map<DeliveryStatus, Long> counts = new EnumMap<>(DeliveryStatus.class);
        deliveries.forEach(delivery -> counts.merge(delivery.status(), 1L, Long::sum));
        return counts;
    }

    public String id() {
        return id;
    }

    public NotificationRequest request() {
        return request;
    }

    public Instant createdAt() {
        return createdAt;
    }

    public List<Delivery> deliveries() {
        return deliveries;
    }
}
