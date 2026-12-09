package com.lld.ecommerce.inventory;

import com.lld.ecommerce.model.Location;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Predicate;

/**
 * Decides which warehouses send which units of an order. A strategy, because the business answer changes: the
 * fastest delivery, the fewest parcels, or the lowest cost each give a different split.
 */
public interface AllocationStrategy {

    /**
     * Splits the lines over warehouses. {@code stock} gives, for each product, the units each warehouse can still
     * promise (only warehouses that have some). Returns empty if some line cannot be filled.
     */
    Optional<List<Allocation>> allocate(List<LineRequest> lines, Map<String, Map<Warehouse, Integer>> stock, Location shipTo);

    /** Nearest first; ties by id, so that the same request is always split the same way. */
    static Comparator<Warehouse> byDistanceFrom(Location shipTo) {
        return Comparator.<Warehouse>comparingDouble(w -> w.location().distanceKm(shipTo)).thenComparing(Warehouse::id);
    }

    /** Fills each line from the nearest warehouses first, using only the warehouses {@code allowed}. */
    static Optional<List<Allocation>> nearestFirst(List<LineRequest> lines, Map<String, Map<Warehouse, Integer>> stock,
                                                   Location shipTo, Predicate<Warehouse> allowed) {
        List<Allocation> allocations = new ArrayList<>();
        for (LineRequest line : lines) {
            Map<Warehouse, Integer> have = stock.getOrDefault(line.sku(), Map.of());
            int needed = line.quantity();
            for (Warehouse warehouse : have.keySet().stream().filter(allowed).sorted(byDistanceFrom(shipTo)).toList()) {
                int take = Math.min(needed, have.get(warehouse));
                if (take > 0) {
                    allocations.add(new Allocation(line.sku(), warehouse.id(), take));
                    needed -= take;
                }
                if (needed == 0) {
                    break;
                }
            }
            if (needed > 0) {
                return Optional.empty();
            }
        }
        return Optional.of(allocations);
    }
}
