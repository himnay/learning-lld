package com.lld.fooddelivery.cart;

import com.lld.fooddelivery.FoodDeliveryException;
import com.lld.fooddelivery.model.MenuItem;
import com.lld.fooddelivery.model.Restaurant;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * One customer's cart. It holds dishes from a single restaurant, because one order is cooked by one
 * kitchen and carried by one partner. Every change bumps the version.
 */
public final class Cart {

    private String restaurantId;
    private String restaurantName;
    private final Map<String, Integer> quantities = new LinkedHashMap<>();
    private long version;

    public synchronized CartSnapshot add(Restaurant restaurant, MenuItem item, int quantity, int maxPerItem,
                                         boolean startNewCart) {
        if (quantity <= 0) {
            throw new FoodDeliveryException("Quantity must be at least 1");
        }
        if (!quantities.isEmpty() && !restaurant.id().equals(restaurantId)) {
            if (!startNewCart) {
                throw new FoodDeliveryException("Your cart has items from " + restaurantName
                        + ". Start a new cart to order from " + restaurant.name());
            }
            quantities.clear();
        }
        int total = quantities.getOrDefault(item.id(), 0) + quantity;
        if (total > maxPerItem) {
            throw new FoodDeliveryException("You can order at most " + maxPerItem + " of " + item.name());
        }
        restaurantId = restaurant.id();
        restaurantName = restaurant.name();
        quantities.put(item.id(), total);
        version++;
        return snapshot();
    }

    public synchronized CartSnapshot remove(String itemId) {
        if (quantities.remove(itemId) != null) {
            version++;
        }
        return snapshot();
    }

    public synchronized void clear() {
        quantities.clear();
        version++;
    }

    /** Clears the cart only if nothing changed since {@code expectedVersion} (a newer cart is kept). */
    public synchronized boolean clearIfVersion(long expectedVersion) {
        if (version != expectedVersion) {
            return false;
        }
        clear();
        return true;
    }

    public synchronized CartSnapshot snapshot() {
        return new CartSnapshot(quantities.isEmpty() ? null : restaurantId,
                Collections.unmodifiableMap(new LinkedHashMap<>(quantities)), version);
    }
}
