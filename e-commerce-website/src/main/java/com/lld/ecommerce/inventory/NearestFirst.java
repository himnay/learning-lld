package com.lld.ecommerce.inventory;

import com.lld.ecommerce.model.Location;

import java.util.List;
import java.util.Map;
import java.util.Optional;

/** Every unit comes from the nearest warehouse that has it: the fastest delivery, but possibly many parcels. */
public final class NearestFirst implements AllocationStrategy {

    @Override
    public Optional<List<Allocation>> allocate(List<LineRequest> lines, Map<String, Map<Warehouse, Integer>> stock, Location shipTo) {
        return AllocationStrategy.nearestFirst(lines, stock, shipTo, warehouse -> true);
    }

    @Override
    public String toString() {
        return "nearest first";
    }
}
