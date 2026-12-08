package com.lld.parkinglot.strategy.allocation;

import com.lld.parkinglot.model.ParkingFloor;
import com.lld.parkinglot.model.ParkingSpot;
import com.lld.parkinglot.model.Vehicle;

import java.util.List;
import java.util.Optional;

/**
 * Strategy pattern: decides which bay a vehicle gets. Implementations must claim the bay
 * atomically (via {@link ParkingFloor#claimNearest}) so they stay correct under concurrency.
 */
@FunctionalInterface
public interface SpotAllocationStrategy {

    Optional<ParkingSpot> allocate(List<ParkingFloor> floors, Vehicle vehicle);
}
