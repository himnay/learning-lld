package com.lld.fooddelivery.cart;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

public final class CartService {

    private final Map<String, Cart> carts = new ConcurrentHashMap<>();

    public Cart cart(String customerId) {
        return carts.computeIfAbsent(customerId, id -> new Cart());
    }
}
