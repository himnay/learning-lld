package com.lld.fooddelivery.dispatch;

import com.lld.fooddelivery.geo.GeoPoint;

import java.time.Instant;

/** An order that needs a partner: where to collect it, where to take it and when the food will be ready. */
public record DispatchRequest(String orderId, GeoPoint pickup, GeoPoint dropoff, Instant readyAt, Instant requestedAt) { }
