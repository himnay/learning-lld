package com.lld.airline.network;

import java.time.Duration;
import java.time.ZoneId;

/**
 * An airport: its code, city, time zone, the minimum time needed to change planes there, and its position (for
 * distances, which set denied-boarding compensation).
 */
public record Airport(String code, String city, ZoneId zone, Duration minimumConnection, double latitude,
                      double longitude) {

    private static final double EARTH_RADIUS_KM = 6371.0;

    public Airport {
        if (code == null || !code.matches("[A-Z]{3}")) {
            throw new IllegalArgumentException("An airport code is three capital letters");
        }
    }

    /** Great-circle distance, by the haversine formula. */
    public double distanceKm(Airport other) {
        double lat1 = Math.toRadians(latitude);
        double lat2 = Math.toRadians(other.latitude);
        double dLat = lat2 - lat1;
        double dLon = Math.toRadians(other.longitude - longitude);
        double h = Math.pow(Math.sin(dLat / 2), 2) + Math.cos(lat1) * Math.cos(lat2) * Math.pow(Math.sin(dLon / 2), 2);
        return 2 * EARTH_RADIUS_KM * Math.asin(Math.sqrt(h));
    }
}
