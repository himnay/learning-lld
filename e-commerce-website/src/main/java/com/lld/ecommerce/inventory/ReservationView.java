package com.lld.ecommerce.inventory;

import java.time.Instant;
import java.util.List;

/** What a reservation holds right now, and until when (no time once committed). */
public record ReservationView(String id, ReservationStatus status, List<Allocation> units, Instant expiresAt) {

    public ReservationView {
        units = List.copyOf(units);
    }

    public int units(String sku) {
        return units.stream().filter(a -> a.sku().equals(sku)).mapToInt(Allocation::quantity).sum();
    }

    public int total() {
        return units.stream().mapToInt(Allocation::quantity).sum();
    }

    public List<String> warehouses() {
        return units.stream().map(Allocation::warehouseId).distinct().toList();
    }
}
