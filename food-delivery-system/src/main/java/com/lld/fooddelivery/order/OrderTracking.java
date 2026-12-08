package com.lld.fooddelivery.order;

import com.lld.fooddelivery.geo.GeoPoint;

import java.time.Instant;

/** What the tracking screen shows. Partner location and ETA are null when not known or not relevant. */
public record OrderTracking(String orderId, OrderStatus status, String partnerId, GeoPoint partnerLocation,
                            Instant estimatedDeliveryAt) { }
