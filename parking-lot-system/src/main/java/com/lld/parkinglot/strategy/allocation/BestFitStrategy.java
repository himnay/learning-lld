package com.lld.parkinglot.strategy.allocation;

import com.lld.parkinglot.model.ParkingFloor;
import com.lld.parkinglot.model.ParkingSpot;
import com.lld.parkinglot.model.SpotType;
import com.lld.parkinglot.model.Vehicle;

import java.util.List;
import java.util.Optional;

/**
 * Smallest fitting bay anywhere in the lot, then lowest floor, then nearest to the entrance.
 * Maximises utilisation: a motorcycle never blocks a truck bay while a motorcycle bay is free.
 */
public final class BestFitStrategy implements SpotAllocationStrategy {

    @Override
    public Optional<ParkingSpot> allocate(List<ParkingFloor> floors, Vehicle vehicle) {
        for (SpotType type : vehicle.type().compatibleSpots()) {
            for (ParkingFloor floor : floors) {
                Optional<ParkingSpot> spot = floor.claimNearest(type, vehicle);
                if (spot.isPresent()) {
                    return spot;
                }
            }
        }
        return Optional.empty();
    }
}
