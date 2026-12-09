package com.lld.ecommerce.inventory;

import com.lld.ecommerce.model.Location;

import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * The fewest parcels, then the shortest total distance. Choosing the fewest warehouses that can fill every line is
 * set cover, which is NP-hard, so the smallest set is found exactly (every subset) only while at most
 * {@code exactLimit} warehouses could help; beyond that the greedy rule picks, which is within a factor of ln(n) of
 * the best. Each line is then filled nearest first within the chosen set.
 */
public final class FewestShipments implements AllocationStrategy {

    private final int exactLimit;

    public FewestShipments() {
        this(12);
    }

    /** Searches every subset when at most {@code exactLimit} warehouses could help (up to 20), greedily otherwise. */
    public FewestShipments(int exactLimit) {
        if (exactLimit < 0 || exactLimit > 20) {
            throw new IllegalArgumentException("The exact search is for at most 20 warehouses, not " + exactLimit);
        }
        this.exactLimit = exactLimit;
    }

    @Override
    public Optional<List<Allocation>> allocate(List<LineRequest> lines, Map<String, Map<Warehouse, Integer>> stock, Location shipTo) {
        List<Warehouse> candidates = lines.stream()
                .flatMap(line -> stock.getOrDefault(line.sku(), Map.of()).keySet().stream())
                .distinct()
                .sorted(AllocationStrategy.byDistanceFrom(shipTo))
                .toList();
        Set<Warehouse> chosen = candidates.size() <= exactLimit
                ? smallestSet(lines, stock, candidates, shipTo)
                : greedySet(lines, stock, candidates);
        return chosen == null ? Optional.empty() : AllocationStrategy.nearestFirst(lines, stock, shipTo, chosen::contains);
    }

    /** Tries every subset: the fewest warehouses that cover every line, then the least total distance. */
    private static Set<Warehouse> smallestSet(List<LineRequest> lines, Map<String, Map<Warehouse, Integer>> stock,
                                              List<Warehouse> candidates, Location shipTo) {
        int n = candidates.size();
        double[] distance = new double[n];
        for (int i = 0; i < n; i++) {
            distance[i] = candidates.get(i).location().distanceKm(shipTo);
        }
        int best = -1;
        int bestCount = Integer.MAX_VALUE;
        double bestDistance = Double.MAX_VALUE;
        for (int mask = 1; mask < 1 << n; mask++) {
            int count = Integer.bitCount(mask);
            if (count > bestCount) {
                continue;
            }
            double total = 0;
            for (int i = 0; i < n; i++) {
                if ((mask & 1 << i) != 0) {
                    total += distance[i];
                }
            }
            if (count == bestCount && total >= bestDistance) {
                continue;
            }
            if (covers(lines, stock, candidates, mask)) {
                best = mask;
                bestCount = count;
                bestDistance = total;
            }
        }
        if (best < 0) {
            return null;
        }
        Set<Warehouse> chosen = new HashSet<>();
        for (int i = 0; i < n; i++) {
            if ((best & 1 << i) != 0) {
                chosen.add(candidates.get(i));
            }
        }
        return chosen;
    }

    private static boolean covers(List<LineRequest> lines, Map<String, Map<Warehouse, Integer>> stock,
                                  List<Warehouse> candidates, int mask) {
        for (LineRequest line : lines) {
            Map<Warehouse, Integer> have = stock.getOrDefault(line.sku(), Map.of());
            int units = 0;
            for (int i = 0; i < candidates.size(); i++) {
                if ((mask & 1 << i) != 0) {
                    units += have.getOrDefault(candidates.get(i), 0);
                }
            }
            if (units < line.quantity()) {
                return false;
            }
        }
        return true;
    }

    /** Set cover's greedy rule: keep adding the warehouse that fills the most still-missing units (nearest on ties). */
    private static Set<Warehouse> greedySet(List<LineRequest> lines, Map<String, Map<Warehouse, Integer>> stock,
                                            List<Warehouse> candidates) {
        Map<String, Integer> missing = new LinkedHashMap<>();
        lines.forEach(line -> missing.put(line.sku(), line.quantity()));
        Set<Warehouse> chosen = new LinkedHashSet<>();
        while (!missing.isEmpty()) {
            Warehouse best = null;
            int bestUnits = 0;
            for (Warehouse warehouse : candidates) {
                if (chosen.contains(warehouse)) {
                    continue;
                }
                int units = 0;
                for (Map.Entry<String, Integer> need : missing.entrySet()) {
                    units += Math.min(need.getValue(), stock.getOrDefault(need.getKey(), Map.of()).getOrDefault(warehouse, 0));
                }
                if (units > bestUnits) {
                    best = warehouse;
                    bestUnits = units;
                }
            }
            if (best == null) {
                return null;
            }
            chosen.add(best);
            for (Iterator<Map.Entry<String, Integer>> it = missing.entrySet().iterator(); it.hasNext(); ) {
                Map.Entry<String, Integer> need = it.next();
                int left = need.getValue() - stock.getOrDefault(need.getKey(), Map.of()).getOrDefault(best, 0);
                if (left <= 0) {
                    it.remove();
                } else {
                    need.setValue(left);
                }
            }
        }
        return chosen;
    }

    @Override
    public String toString() {
        return "fewest shipments";
    }
}
