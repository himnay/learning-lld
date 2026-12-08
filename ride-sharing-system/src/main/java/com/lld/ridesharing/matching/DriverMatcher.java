package com.lld.ridesharing.matching;

import com.lld.ridesharing.driver.Driver;
import com.lld.ridesharing.driver.DriverStatus;
import com.lld.ridesharing.geo.DriverIndex;
import com.lld.ridesharing.geo.GeoPoint;
import com.lld.ridesharing.geo.TravelEstimator;
import com.lld.ridesharing.model.RideType;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.function.Function;

/**
 * Finds drivers for a pickup: the geohash index narrows the search to a few cells, then each driver is checked
 * exactly (free, fresh location, right car, within the radius) and the ranker orders them.
 */
public final class DriverMatcher {

    private final DriverIndex index;
    private final Function<String, Driver> drivers;
    private final TravelEstimator travel;
    private final DriverRanker ranker;
    private final Duration staleAfter;

    public DriverMatcher(DriverIndex index, Function<String, Driver> drivers, TravelEstimator travel,
                         DriverRanker ranker, Duration staleAfter) {
        this.index = index;
        this.drivers = drivers;
        this.travel = travel;
        this.ranker = ranker;
        this.staleAfter = staleAfter;
    }

    public List<Candidate> candidates(GeoPoint pickup, RideType type, double radiusKm, Set<String> excluded,
                                      Instant now) {
        List<Candidate> found = new ArrayList<>();
        for (String id : index.near(pickup, radiusKm)) {
            Driver driver = drivers.apply(id);
            if (driver == null || excluded.contains(id) || !isFree(driver, type, now)) {
                continue;
            }
            GeoPoint at = driver.location();
            double km = at.distanceKm(pickup);
            if (km <= radiusKm) {
                found.add(new Candidate(driver, km, travel.eta(at, pickup)));
            }
        }
        return ranker.rank(found);
    }

    /** Free drivers for this ride type whose position lies in the zone (a geohash prefix). */
    public int freeDriversIn(String zone, RideType type, Instant now) {
        return (int) index.inCell(zone).stream()
                .map(drivers)
                .filter(driver -> driver != null && isFree(driver, type, now))
                .count();
    }

    private boolean isFree(Driver driver, RideType type, Instant now) {
        return driver.status() == DriverStatus.AVAILABLE
                && driver.vehicle().serves(type)
                && driver.isFresh(now, staleAfter);
    }
}
