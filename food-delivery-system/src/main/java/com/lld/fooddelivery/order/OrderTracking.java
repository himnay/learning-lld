package com.lld.fooddelivery.order;

import com.lld.fooddelivery.geo.GeoPoint;

import java.time.Instant;

/** What the tracking screen shows. The location is null when unknown or the order is over; the time, when nothing will arrive. */
public record OrderTracking(String orderId, OrderStatus status, String partnerId, GeoPoint partnerLocation,
                            Instant estimatedDeliveryAt) { }
