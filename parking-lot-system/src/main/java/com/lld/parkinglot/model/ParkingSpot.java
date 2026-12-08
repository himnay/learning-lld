package com.lld.parkinglot.model;

import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;

/**
 * One physical bay. Occupancy is an {@link AtomicReference}, so claiming a bay is a single
 * compare-and-set: two gates racing for the same bay can never both win.
 */
public final class ParkingSpot {

    private final String id;
    private final int floor;
    private final SpotType type;
    private final int distanceFromEntrance;
    private final AtomicReference<Vehicle> occupant = new AtomicReference<>();
    private volatile boolean outOfService;

    public ParkingSpot(String id, int floor, SpotType type, int distanceFromEntrance) {
        this.id = Objects.requireNonNull(id, "id");
        this.type = Objects.requireNonNull(type, "type");
        if (distanceFromEntrance < 0) {
            throw new IllegalArgumentException("distanceFromEntrance must be >= 0");
        }
        this.floor = floor;
        this.distanceFromEntrance = distanceFromEntrance;
    }

    /** @return true if this caller won the bay. */
    public boolean tryOccupy(Vehicle vehicle) {
        return occupant.compareAndSet(null, Objects.requireNonNull(vehicle, "vehicle"));
    }

    /** Frees the bay. Fails loudly if a different vehicle is parked here (bug or tampering). */
    public void release(Vehicle expected) {
        if (!occupant.compareAndSet(expected, null)) {
            throw new IllegalStateException("Spot " + id + " is not occupied by " + expected);
        }
    }

    public boolean isFree() {
        return occupant.get() == null;
    }

    /** Under maintenance: never handed out, even if empty. */
    public boolean isOutOfService() {
        return outOfService;
    }

    void setOutOfService(boolean outOfService) {
        this.outOfService = outOfService;
    }

    public Optional<Vehicle> occupant() {
        return Optional.ofNullable(occupant.get());
    }

    public String id() {
        return id;
    }

    public int floor() {
        return floor;
    }

    public SpotType type() {
        return type;
    }

    public int distanceFromEntrance() {
        return distanceFromEntrance;
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof ParkingSpot other && id.equals(other.id);
    }

    @Override
    public int hashCode() {
        return id.hashCode();
    }

    @Override
    public String toString() {
        return id + "(" + type + ", floor " + floor + ")";
    }
}
