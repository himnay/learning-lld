package com.lld.parkinglot.model;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.NavigableSet;
import java.util.Optional;
import java.util.concurrent.ConcurrentSkipListSet;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * A floor keeps one concurrent, distance-ordered pool of free bays per {@link SpotType}.
 * {@link ConcurrentSkipListSet#pollFirst()} removes the nearest bay atomically, so claiming is
 * O(log n), lock-free, and two threads can never receive the same bay.
 *
 * <p>Invariant: {@code freeCount[type]} changes only when a bay actually enters or leaves the
 * pool (successful add/remove/poll), so the counter can never drift from the pool.
 */
public final class ParkingFloor {

    private static final Comparator<ParkingSpot> NEAREST_FIRST =
            Comparator.comparingInt(ParkingSpot::distanceFromEntrance).thenComparing(ParkingSpot::id);

    private final int number;
    private final List<ParkingSpot> spots;
    private final Map<String, ParkingSpot> spotsById = new HashMap<>();
    private final Map<SpotType, NavigableSet<ParkingSpot>> freeSpots = new EnumMap<>(SpotType.class);
    // ConcurrentSkipListSet.size() is O(n) and only approximate, so keep O(1) counters next to it.
    private final Map<SpotType, AtomicInteger> freeCount = new EnumMap<>(SpotType.class);
    private final Map<SpotType, Integer> capacity = new EnumMap<>(SpotType.class);

    public ParkingFloor(int number, List<ParkingSpot> spots) {
        this.number = number;
        this.spots = List.copyOf(spots);
        for (SpotType type : SpotType.values()) {
            freeSpots.put(type, new ConcurrentSkipListSet<>(NEAREST_FIRST));
            freeCount.put(type, new AtomicInteger());
            capacity.put(type, 0);
        }
        for (ParkingSpot spot : this.spots) {
            if (spot.floor() != number) {
                throw new IllegalArgumentException(spot + " does not belong to floor " + number);
            }
            if (spotsById.putIfAbsent(spot.id(), spot) != null) {
                throw new IllegalArgumentException("Duplicate spot id " + spot.id());
            }
            capacity.merge(spot.type(), 1, Integer::sum);
            updatePool(spot);
        }
    }

    /** Convenience factory: generates bays with ids like {@code F1-C3} and increasing distance. */
    public static ParkingFloor of(int number, Map<SpotType, Integer> layout) {
        List<ParkingSpot> spots = new ArrayList<>();
        int distance = 0;
        for (SpotType type : SpotType.values()) {
            int count = layout.getOrDefault(type, 0);
            for (int i = 1; i <= count; i++) {
                spots.add(new ParkingSpot("F" + number + "-" + type.name().charAt(0) + i, number, type, distance++));
            }
        }
        return new ParkingFloor(number, spots);
    }

    /** Atomically claims the nearest free bay of {@code type}, or empty if none is left. */
    public Optional<ParkingSpot> claimNearest(SpotType type, Vehicle vehicle) {
        NavigableSet<ParkingSpot> pool = freeSpots.get(type);
        ParkingSpot spot;
        while ((spot = pool.pollFirst()) != null) {
            freeCount.get(type).decrementAndGet(); // the bay left the pool, whatever happens next
            // A bay blocked a moment ago may still be in the pool: skip it (it stays out until repaired).
            if (!spot.isOutOfService() && spot.tryOccupy(vehicle)) {
                return Optional.of(spot);
            }
        }
        return Optional.empty();
    }

    public void release(ParkingSpot spot, Vehicle vehicle) {
        requireOwnSpot(spot);
        spot.release(vehicle);
        updatePool(spot);
    }

    /** Blocks a bay for maintenance. If a car is in it, the bay stays out of the pool when that car leaves. */
    public void markOutOfService(String spotId) {
        ParkingSpot spot = spot(spotId);
        spot.setOutOfService(true);
        updatePool(spot);
    }

    public void returnToService(String spotId) {
        ParkingSpot spot = spot(spotId);
        spot.setOutOfService(false);
        updatePool(spot);
    }

    public ParkingSpot spot(String spotId) {
        ParkingSpot spot = spotsById.get(spotId);
        if (spot == null) {
            throw new IllegalArgumentException("No spot " + spotId + " on floor " + number);
        }
        return spot;
    }

    public int available(SpotType type) {
        return freeCount.get(type).get();
    }

    public int capacity(SpotType type) {
        return capacity.get(type);
    }

    public int totalAvailable() {
        return freeCount.values().stream().mapToInt(AtomicInteger::get).sum();
    }

    public int totalCapacity() {
        return spots.size();
    }

    public int number() {
        return number;
    }

    public List<ParkingSpot> spots() {
        return spots;
    }

    /** Fraction of occupied bays across floors (0.0 - 1.0). Feeds dynamic pricing. */
    public static double occupancyOf(Collection<ParkingFloor> floors) {
        int total = 0;
        int free = 0;
        for (ParkingFloor floor : floors) {
            total += floor.totalCapacity();
            free += floor.totalAvailable();
        }
        return total == 0 ? 0.0 : 1.0 - (double) free / total;
    }

    /**
     * Puts the bay into the pool or takes it out, as its state demands now. Callers change the bay first. If a car
     * leaves while a repair starts or ends, the lock on this one bay makes the later call see both changes.
     */
    private void updatePool(ParkingSpot spot) {
        NavigableSet<ParkingSpot> pool = freeSpots.get(spot.type());
        AtomicInteger count = freeCount.get(spot.type());
        synchronized (spot) {
            if (spot.isFree() && !spot.isOutOfService()) {
                if (pool.add(spot)) {
                    count.incrementAndGet();
                }
            } else if (pool.remove(spot)) {
                count.decrementAndGet();
            }
        }
    }

    private void requireOwnSpot(ParkingSpot spot) {
        if (spotsById.get(spot.id()) != spot) {
            throw new IllegalArgumentException(spot + " is not on floor " + number);
        }
    }
}
