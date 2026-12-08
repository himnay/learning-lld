package com.lld.fooddelivery.order;

import com.lld.fooddelivery.geo.GeoPoint;
import com.lld.fooddelivery.model.OrderLine;
import com.lld.fooddelivery.pricing.PriceBreakdown;

import java.time.Duration;
import java.time.Instant;
import java.util.List;

/**
 * The price shown at checkout, locked until {@code expiresAt}: placing the order charges exactly this,
 * even if menu prices, surge or coupon rules change in between. Single use.
 */
public record Quote(String id, String customerId, String restaurantId, List<OrderLine> lines, GeoPoint dropoff,
                    String couponCode, PriceBreakdown price, Duration estimatedDelivery, Instant expiresAt,
                    long cartVersion) {

    public Quote {
        lines = List.copyOf(lines);
    }
}
