package com.lld.ecommerce.inventory;

import com.lld.ecommerce.model.Location;

/**
 * Units a reservation will take from a pool (the stock set aside for a flash sale) when it is committed, from the
 * pool's warehouses nearest to {@code shipTo}.
 */
public record PoolTake(String poolId, String sku, int quantity, Location shipTo) {
}
