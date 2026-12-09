package com.lld.ecommerce.events;

import com.lld.ecommerce.events.DomainEvent.LinesCancelled;
import com.lld.ecommerce.events.DomainEvent.OrderPlaced;
import com.lld.ecommerce.events.DomainEvent.ReturnReceived;

import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Net units sold per product: placed, less cancelled, less returned. The kind of consumer that must not count an
 * event twice, which is what the inbox in front of it is for.
 */
public final class SalesLedger implements EventHandler {

    private final Map<String, Integer> units = new ConcurrentHashMap<>();

    @Override
    public void handle(OutboxEvent event) {
        switch (event.payload()) {
            case OrderPlaced placed -> placed.units().forEach((sku, n) -> units.merge(sku, n, Integer::sum));
            case LinesCancelled cancelled -> cancelled.units().forEach((sku, n) -> units.merge(sku, -n, Integer::sum));
            case ReturnReceived returned -> units.merge(returned.sku(), -returned.quantity(), Integer::sum);
            default -> {
            }
        }
    }

    public int unitsSold(String sku) {
        return units.getOrDefault(sku, 0);
    }

    public Map<String, Integer> all() {
        return new TreeMap<>(units);
    }
}
