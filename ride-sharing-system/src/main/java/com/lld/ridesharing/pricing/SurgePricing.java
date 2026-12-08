package com.lld.ridesharing.pricing;

import com.lld.ridesharing.geo.GeoPoint;
import com.lld.ridesharing.geo.Geohash;
import com.lld.ridesharing.model.RideType;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Comparator;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Surge per zone and ride type: ride requests in the zone over the last few minutes, divided by the free drivers
 * there now. The highest step the ratio reaches sets the multiplier. A zone is a geohash cell (precision 5 is
 * about 5 km x 4 km at mid latitudes).
 */
public final class SurgePricing {

    /** From {@code demandPerDriver} requests per free driver, prices are multiplied by {@code multiplier}. */
    public record Step(double demandPerDriver, double multiplier) {
    }

    private final List<Step> steps;
    private final Duration window;
    private final int zonePrecision;
    private final Map<String, Deque<Instant>> requests = new ConcurrentHashMap<>();

    public SurgePricing(List<Step> steps, Duration window, int zonePrecision) {
        this.steps = steps.stream().sorted(Comparator.comparingDouble(Step::demandPerDriver)).toList();
        this.window = window;
        this.zonePrecision = zonePrecision;
    }

    /** Prices that never surge. */
    public static SurgePricing none() {
        return new SurgePricing(List.of(), Duration.ofMinutes(10), 5);
    }

    public String zoneOf(GeoPoint point) {
        return Geohash.encode(point, zonePrecision);
    }

    public void recordRequest(String zone, RideType type, Instant at) {
        Deque<Instant> times = requests.computeIfAbsent(key(zone, type), key -> new ArrayDeque<>());
        synchronized (times) {
            times.addLast(at);
        }
    }

    /** Requests in the window ending now; older ones are dropped as a side effect. */
    public int recentRequests(String zone, RideType type, Instant now) {
        Deque<Instant> times = requests.get(key(zone, type));
        if (times == null) {
            return 0;
        }
        synchronized (times) {
            Instant cutoff = now.minus(window);
            while (!times.isEmpty() && !times.peekFirst().isAfter(cutoff)) {
                times.pollFirst();
            }
            return times.size();
        }
    }

    public double multiplier(int demand, int freeDrivers) {
        double perDriver = (double) demand / Math.max(1, freeDrivers);
        double multiplier = 1.0;
        for (Step step : steps) {
            if (perDriver >= step.demandPerDriver()) {
                multiplier = step.multiplier();
            }
        }
        return multiplier;
    }

    private static String key(String zone, RideType type) {
        return zone + "/" + type;
    }
}
