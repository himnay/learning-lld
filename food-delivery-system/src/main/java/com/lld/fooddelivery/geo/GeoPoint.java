package com.lld.fooddelivery.geo;

/**
 * A latitude/longitude pair in degrees. Distances use the haversine formula: the great-circle distance
 * on a sphere, accurate to about 0.5% for the few kilometres a delivery covers.
 */
public record GeoPoint(double lat, double lng) {

    static final double EARTH_RADIUS_KM = 6371.0088;

    public GeoPoint {
        if (Double.isNaN(lat) || Double.isNaN(lng) || lat < -90 || lat > 90 || lng < -180 || lng > 180) {
            throw new IllegalArgumentException("Invalid coordinate " + lat + ", " + lng);
        }
    }

    public double distanceKm(GeoPoint other) {
        double dLat = Math.toRadians(other.lat - lat);
        double dLng = Math.toRadians(other.lng - lng);
        double a = Math.pow(Math.sin(dLat / 2), 2)
                + Math.cos(Math.toRadians(lat)) * Math.cos(Math.toRadians(other.lat)) * Math.pow(Math.sin(dLng / 2), 2);
        return 2 * EARTH_RADIUS_KM * Math.asin(Math.min(1, Math.sqrt(a)));
    }

    /** The point the given distances north and east of this one (negative for south and west). */
    public GeoPoint offsetKm(double northKm, double eastKm) {
        double newLat = lat + Math.toDegrees(northKm / EARTH_RADIUS_KM);
        double newLng = lng + Math.toDegrees(eastKm / (EARTH_RADIUS_KM * Math.cos(Math.toRadians(lat))));
        return new GeoPoint(newLat, newLng > 180 ? newLng - 360 : newLng < -180 ? newLng + 360 : newLng);
    }
}
