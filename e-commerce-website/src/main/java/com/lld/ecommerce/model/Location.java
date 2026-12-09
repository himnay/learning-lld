package com.lld.ecommerce.model;

/** A named point on the map: a warehouse or a delivery address. */
public record Location(String name, double latitude, double longitude) {

    private static final double EARTH_RADIUS_KM = 6371.0;

    public Location {
        if (latitude < -90 || latitude > 90 || longitude < -180 || longitude > 180) {
            throw new IllegalArgumentException("No such place: " + latitude + ", " + longitude);
        }
    }

    /** Great-circle distance (haversine): a fair stand-in for delivery time and cost. */
    public double distanceKm(Location other) {
        double lat1 = Math.toRadians(latitude);
        double lat2 = Math.toRadians(other.latitude);
        double dLat = lat2 - lat1;
        double dLon = Math.toRadians(other.longitude - longitude);
        double h = Math.pow(Math.sin(dLat / 2), 2) + Math.cos(lat1) * Math.cos(lat2) * Math.pow(Math.sin(dLon / 2), 2);
        return 2 * EARTH_RADIUS_KM * Math.asin(Math.sqrt(h));
    }

    @Override
    public String toString() {
        return name;
    }
}
