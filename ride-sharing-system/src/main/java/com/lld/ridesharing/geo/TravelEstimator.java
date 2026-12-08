package com.lld.ridesharing.geo;

import java.time.Duration;

/**
 * Road distance and time without a map service: straight-line distance times a road factor, at an average
 * city speed. In production this is a routing service with live traffic; the interface stays the same.
 */
public record TravelEstimator(double roadFactor, double averageSpeedKmh) {

    public static TravelEstimator city() {
        return new TravelEstimator(1.3, 30);
    }

    public double routeKm(GeoPoint from, GeoPoint to) {
        return from.distanceKm(to) * roadFactor;
    }

    public Duration duration(double km) {
        return Duration.ofSeconds(Math.round(km / averageSpeedKmh * 3600));
    }

    public Duration eta(GeoPoint from, GeoPoint to) {
        return duration(routeKm(from, to));
    }
}
