package com.lld.ridesharing.geo;

/** A position in degrees. */
public record GeoPoint(double latitude, double longitude) {

    private static final double EARTH_RADIUS_KM = 6371.0;

    public GeoPoint {
        if (latitude < -90 || latitude > 90 || longitude < -180 || longitude > 180) {
            throw new IllegalArgumentException("Not a position on Earth: " + latitude + ", " + longitude);
        }
    }

    /** Great-circle distance (haversine). */
    public double distanceKm(GeoPoint other) {
        double dLat = Math.toRadians(other.latitude - latitude);
        double dLon = Math.toRadians(other.longitude - longitude);
        double a = Math.sin(dLat / 2) * Math.sin(dLat / 2)
                + Math.cos(Math.toRadians(latitude)) * Math.cos(Math.toRadians(other.latitude))
                * Math.sin(dLon / 2) * Math.sin(dLon / 2);
        return 2 * EARTH_RADIUS_KM * Math.asin(Math.min(1, Math.sqrt(a)));
    }

    /** The point {@code northKm} north and {@code eastKm} east of this one (good enough for city distances). */
    public GeoPoint offsetKm(double northKm, double eastKm) {
        double lat = latitude + northKm / 111.195;
        double lon = longitude + eastKm / (111.195 * Math.cos(Math.toRadians(latitude)));
        return new GeoPoint(lat, lon);
    }

    @Override
    public String toString() {
        return String.format("(%.5f, %.5f)", latitude, longitude);
    }
}
