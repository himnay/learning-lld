package com.lld.fooddelivery.geo;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Uniform grid spatial index. The globe is cut into cells of {@code cellDegrees} by {@code cellDegrees};
 * each id lives in the cell that contains its point. A radius query reads only the cells that overlap
 * the query's bounding box and then filters by exact distance, so its cost depends on how many ids are
 * nearby, not on how many exist. Longitude wraps, so a query near the antimeridian sees both sides.
 * <p>
 * Thread-safe. Moving an id runs inside {@code positions.compute} for that id, and each cell is changed
 * inside {@code cells.compute} for that cell, so concurrent moves never lose an id.
 */
public final class GridIndex {

    public record Hit(String id, GeoPoint point, double distanceKm) { }

    private record Cell(int row, int col) { }

    private final double cellDegrees;
    private final int rows;
    private final int cols;
    private final ConcurrentHashMap<String, GeoPoint> positions = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<Cell, Set<String>> cells = new ConcurrentHashMap<>();

    public GridIndex(double cellDegrees) {
        if (!(cellDegrees > 0 && cellDegrees <= 10)) {
            throw new IllegalArgumentException("Cell size must be in (0, 10] degrees");
        }
        this.cellDegrees = cellDegrees;
        this.rows = (int) Math.ceil(180 / cellDegrees - 1e-9); // 1e-9 absorbs binary rounding of e.g. 0.01
        this.cols = (int) Math.ceil(360 / cellDegrees - 1e-9);
    }

    public void put(String id, GeoPoint point) {
        positions.compute(id, (key, old) -> {
            Cell to = cellOf(point);
            Cell from = old == null ? null : cellOf(old);
            if (!to.equals(from)) {
                if (from != null) {
                    removeFromCell(from, key);
                }
                cells.compute(to, (cell, ids) -> {
                    Set<String> set = ids == null ? ConcurrentHashMap.newKeySet() : ids;
                    set.add(key);
                    return set;
                });
            }
            return point;
        });
    }

    public void remove(String id) {
        positions.computeIfPresent(id, (key, old) -> {
            removeFromCell(cellOf(old), key);
            return null;
        });
    }

    public GeoPoint position(String id) {
        return positions.get(id);
    }

    public int size() {
        return positions.size();
    }

    /** Every id within {@code radiusKm} of {@code center}, nearest first (ties by id). */
    public List<Hit> within(GeoPoint center, double radiusKm) {
        double latSpan = Math.toDegrees(radiusKm / GeoPoint.EARTH_RADIUS_KM);
        double cos = Math.max(1e-6, Math.cos(Math.toRadians(center.lat())));
        double lngSpan = latSpan / cos;
        int rowFrom = row(center.lat() - latSpan);
        int rowTo = row(center.lat() + latSpan);
        long colFrom = (long) Math.floor((center.lng() - lngSpan + 180) / cellDegrees);
        long colTo = (long) Math.floor((center.lng() + lngSpan + 180) / cellDegrees);
        if (colTo - colFrom + 1 >= cols) { // the box wraps the whole globe (near a pole): scan every column once
            colFrom = 0;
            colTo = cols - 1;
        }
        Set<String> seen = new HashSet<>();
        List<Hit> hits = new ArrayList<>();
        for (int r = rowFrom; r <= rowTo; r++) {
            for (long c = colFrom; c <= colTo; c++) {
                Set<String> ids = cells.get(new Cell(r, (int) Math.floorMod(c, (long) cols)));
                if (ids == null) {
                    continue;
                }
                for (String id : ids) {
                    GeoPoint point = positions.get(id);
                    if (point != null && seen.add(id)) {
                        double distance = center.distanceKm(point);
                        if (distance <= radiusKm) {
                            hits.add(new Hit(id, point, distance));
                        }
                    }
                }
            }
        }
        hits.sort(Comparator.comparingDouble(Hit::distanceKm).thenComparing(Hit::id));
        return hits;
    }

    private void removeFromCell(Cell cell, String id) {
        cells.computeIfPresent(cell, (c, ids) -> {
            ids.remove(id);
            return ids.isEmpty() ? null : ids;
        });
    }

    private Cell cellOf(GeoPoint point) {
        int col = (int) Math.floorMod((long) Math.floor((point.lng() + 180) / cellDegrees), (long) cols);
        return new Cell(row(point.lat()), col);
    }

    private int row(double lat) {
        return (int) Math.max(0, Math.min(rows - 1, Math.floor((lat + 90) / cellDegrees)));
    }
}
