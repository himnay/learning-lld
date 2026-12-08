package com.lld.ridesharing.geo;

import java.util.HashSet;
import java.util.Map;
import java.util.NavigableMap;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentSkipListMap;
import java.util.stream.Stream;

/**
 * Where drivers are, as a sorted map from fine geohash to driver ids. Any coarser cell is a prefix range of
 * that map, which is exactly how a geohash column with a B-tree index is searched in a database.
 *
 * <p>Updates for one driver must not run concurrently (the caller holds the driver's location lock); updates
 * for different drivers and searches run freely. A moving driver is added to the new cell before leaving the
 * old one, so a search may briefly see them twice (results are a set) but never miss them.
 */
public final class DriverIndex {

    static final int PRECISION = 7; // cells of about 150 m x 150 m

    private final NavigableMap<String, Set<String>> cells = new ConcurrentSkipListMap<>();
    private final Map<String, String> cellOf = new ConcurrentHashMap<>();

    public void update(String driverId, GeoPoint location) {
        String cell = Geohash.encode(location, PRECISION);
        String previous = cellOf.put(driverId, cell);
        if (cell.equals(previous)) {
            return;
        }
        cells.computeIfAbsent(cell, key -> ConcurrentHashMap.newKeySet()).add(driverId);
        if (previous != null) {
            leave(previous, driverId);
        }
    }

    public void remove(String driverId) {
        String previous = cellOf.remove(driverId);
        if (previous != null) {
            leave(previous, driverId);
        }
    }

    /** Drivers in the cells that cover {@code radiusKm} around the point; callers still check exact distance. */
    public Set<String> near(GeoPoint point, double radiusKm) {
        String center = Geohash.encode(point, Math.min(PRECISION, Geohash.precisionFor(radiusKm, point.latitude())));
        Set<String> found = new HashSet<>();
        Stream.concat(Stream.of(center), Geohash.neighbours(center).stream())
                .forEach(prefix -> found.addAll(inCell(prefix)));
        return found;
    }

    /** Drivers whose position starts with this geohash prefix. */
    public Set<String> inCell(String prefix) {
        Set<String> found = new HashSet<>();
        cells.subMap(prefix, true, prefix + "~", false).values().forEach(found::addAll);
        return found;
    }

    /** Empty cells are kept rather than removed: removal could race with a driver arriving in the cell. */
    private void leave(String cell, String driverId) {
        Set<String> drivers = cells.get(cell);
        if (drivers != null) {
            drivers.remove(driverId);
        }
    }
}
