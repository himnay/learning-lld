package com.lld.ridesharing.geo;

import java.util.ArrayList;
import java.util.List;

/**
 * Geohash: interleaves longitude and latitude bits and writes them in base 32, so nearby points usually share
 * a prefix and a cell is a prefix range in a sorted index. "Usually" is the catch: two points a metre apart
 * on either side of a cell edge can share no prefix at all, so a search always covers a cell's 8 neighbours.
 */
public final class Geohash {

    private static final String BASE32 = "0123456789bcdefghjkmnpqrstuvwxyz";
    private static final double KM_PER_DEGREE = 111.195;
    public static final int MAX_PRECISION = 9;

    /** The area a geohash covers. */
    public record Cell(double minLatitude, double maxLatitude, double minLongitude, double maxLongitude) {

        public GeoPoint center() {
            return new GeoPoint((minLatitude + maxLatitude) / 2, (minLongitude + maxLongitude) / 2);
        }

        public double height() {
            return maxLatitude - minLatitude;
        }

        public double width() {
            return maxLongitude - minLongitude;
        }
    }

    private Geohash() {
    }

    public static String encode(GeoPoint point, int precision) {
        double minLat = -90, maxLat = 90, minLon = -180, maxLon = 180;
        StringBuilder hash = new StringBuilder(precision);
        boolean longitudeBit = true;
        int bits = 0;
        int value = 0;
        while (hash.length() < precision) {
            if (longitudeBit) {
                double mid = (minLon + maxLon) / 2;
                if (point.longitude() >= mid) {
                    value = value << 1 | 1;
                    minLon = mid;
                } else {
                    value <<= 1;
                    maxLon = mid;
                }
            } else {
                double mid = (minLat + maxLat) / 2;
                if (point.latitude() >= mid) {
                    value = value << 1 | 1;
                    minLat = mid;
                } else {
                    value <<= 1;
                    maxLat = mid;
                }
            }
            longitudeBit = !longitudeBit;
            if (++bits == 5) {
                hash.append(BASE32.charAt(value));
                bits = 0;
                value = 0;
            }
        }
        return hash.toString();
    }

    public static Cell decode(String hash) {
        double minLat = -90, maxLat = 90, minLon = -180, maxLon = 180;
        boolean longitudeBit = true;
        for (char c : hash.toCharArray()) {
            int value = BASE32.indexOf(c);
            if (value < 0) {
                throw new IllegalArgumentException("Not a geohash: " + hash);
            }
            for (int bit = 4; bit >= 0; bit--) {
                boolean set = (value >> bit & 1) == 1;
                if (longitudeBit) {
                    double mid = (minLon + maxLon) / 2;
                    if (set) {
                        minLon = mid;
                    } else {
                        maxLon = mid;
                    }
                } else {
                    double mid = (minLat + maxLat) / 2;
                    if (set) {
                        minLat = mid;
                    } else {
                        maxLat = mid;
                    }
                }
                longitudeBit = !longitudeBit;
            }
        }
        return new Cell(minLat, maxLat, minLon, maxLon);
    }

    /** The up to 8 cells around this one, of the same size; longitude wraps, the poles do not. */
    public static List<String> neighbours(String hash) {
        Cell cell = decode(hash);
        GeoPoint center = cell.center();
        List<String> around = new ArrayList<>(8);
        for (int dy = -1; dy <= 1; dy++) {
            for (int dx = -1; dx <= 1; dx++) {
                if (dx == 0 && dy == 0) {
                    continue;
                }
                double lat = center.latitude() + dy * cell.height();
                if (lat < -90 || lat > 90) {
                    continue;
                }
                double lon = center.longitude() + dx * cell.width();
                lon = lon >= 180 ? lon - 360 : lon < -180 ? lon + 360 : lon;
                around.add(encode(new GeoPoint(lat, lon), hash.length()));
            }
        }
        return around;
    }

    /**
     * The finest precision whose cells are at least {@code radiusKm} tall and wide at this latitude, so that a
     * cell and its 8 neighbours contain every point within the radius of any point in the cell.
     */
    public static int precisionFor(double radiusKm, double latitude) {
        for (int precision = MAX_PRECISION; precision > 1; precision--) {
            Cell cell = decode(encode(new GeoPoint(latitude, 0), precision));
            double heightKm = cell.height() * KM_PER_DEGREE;
            double widthKm = cell.width() * KM_PER_DEGREE * Math.cos(Math.toRadians(latitude));
            if (heightKm >= radiusKm && widthKm >= radiusKm) {
                return precision;
            }
        }
        return 1;
    }
}
