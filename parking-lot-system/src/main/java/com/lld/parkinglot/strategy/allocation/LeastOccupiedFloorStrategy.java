package com.lld.parkinglot.strategy.allocation;

import com.lld.parkinglot.model.ParkingFloor;
import com.lld.parkinglot.model.ParkingSpot;
import com.lld.parkinglot.model.SpotType;
import com.lld.parkinglot.model.Vehicle;

import java.util.Comparator;
import java.util.List;
import java.util.Optional;

/**
 * Load balancing: picks the floor with the most free bays of the best-fitting type. Spreads
 * traffic across ramps and lifts instead of filling the ground floor first.
 */
public final class LeastOccupiedFloorStrategy implements SpotAllocationStrategy {

    @Override
    public Optional<ParkingSpot> allocate(List<ParkingFloor> floors, Vehicle vehicle) {
        for (SpotType type : vehicle.type().compatibleSpots()) {
            List<ParkingFloor> ordered = floors.stream()
                    .sorted(Comparator.comparingInt((ParkingFloor f) -> f.available(type)).reversed()
                            .thenComparingInt(ParkingFloor::number))
                    .toList();
            for (ParkingFloor floor : ordered) {
                // Counts can be stale by the time we claim; claimNearest is the source of truth.
                Optional<ParkingSpot> spot = floor.claimNearest(type, vehicle);
                if (spot.isPresent()) {
                    return spot;
                }
            }
        }
        return Optional.empty();
    }
}
