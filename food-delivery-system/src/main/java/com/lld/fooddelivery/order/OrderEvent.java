package com.lld.fooddelivery.order;

import java.time.Instant;

/**
 * Published after every order change, for customer, restaurant and partner apps. Events are sent after the
 * order's lock is released, so two of them can arrive out of order: apps keep the highest {@code version}.
 */
public record OrderEvent(String orderId, long version, String customerId, String restaurantId, OrderStatus status,
                         String partnerId, String note, Instant at) { }
