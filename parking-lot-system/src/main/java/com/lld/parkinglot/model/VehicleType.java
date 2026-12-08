package com.lld.parkinglot.model;

import java.util.List;

/**
 * Vehicle categories. Each one lists the spot types it fits in, best fit (smallest) first, so the
 * allocator keeps large bays free for vehicles that actually need them.
 */
public enum VehicleType {
    MOTORCYCLE(List.of(SpotType.MOTORCYCLE, SpotType.COMPACT, SpotType.LARGE)),
    CAR(List.of(SpotType.COMPACT, SpotType.LARGE)),
    ELECTRIC_CAR(List.of(SpotType.EV, SpotType.COMPACT, SpotType.LARGE)),
    TRUCK(List.of(SpotType.LARGE));

    private final List<SpotType> compatibleSpots;

    VehicleType(List<SpotType> compatibleSpots) {
        this.compatibleSpots = compatibleSpots;
    }

    /** Spot types this vehicle can use, in order of preference. */
    public List<SpotType> compatibleSpots() {
        return compatibleSpots;
    }
}
