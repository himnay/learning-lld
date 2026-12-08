package com.lld.fooddelivery.catalog;

import java.time.Duration;

/** One search hit: what the customer sees in the restaurant list. */
public record RestaurantResult(String restaurantId, String name, double distanceKm, Duration estimatedDelivery,
                               double rating) { }
