package com.lld.fooddelivery.geo;

import java.time.Duration;

/**
 * Turns straight-line distance into road distance and riding time. Roads are longer than the crow
 * flies, so a detour factor is applied. Production systems call a routing engine instead; the rest
 * of the design only depends on this interface-like value.
 */
public record TravelEstimator(double roadFactor, double speedKmh) {

    public TravelEstimator {
        if (roadFactor < 1 || speedKmh <= 0) {
            throw new IllegalArgumentException("Road factor must be >= 1 and speed positive");
        }
    }

    /** Two-wheeler in city traffic: roads 30% longer than straight lines, 20 km/h average. */
    public static TravelEstimator cityRiding() {
        return new TravelEstimator(1.3, 20);
    }

    public double roadKm(GeoPoint from, GeoPoint to) {
        return from.distanceKm(to) * roadFactor;
    }

    public Duration travelTime(GeoPoint from, GeoPoint to) {
        return Duration.ofSeconds(Math.round(roadKm(from, to) / speedKmh * 3600));
    }
}
