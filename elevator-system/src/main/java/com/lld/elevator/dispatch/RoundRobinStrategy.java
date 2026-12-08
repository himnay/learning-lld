package com.lld.elevator.dispatch;

import com.lld.elevator.core.ElevatorCar;
import com.lld.elevator.model.HallCall;

import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;

/** Baseline: spreads calls evenly, ignoring position. Good to contrast with ETA dispatch. */
public final class RoundRobinStrategy implements DispatchStrategy {

    private final AtomicInteger next = new AtomicInteger();

    @Override
    public Optional<ElevatorCar> select(List<ElevatorCar> candidates, HallCall call) {
        int size = candidates.size();
        int start = Math.floorMod(next.getAndIncrement(), Math.max(size, 1));
        for (int i = 0; i < size; i++) {
            ElevatorCar car = candidates.get((start + i) % size);
            if (car.isInService() && !car.isFull() && car.servesFloor(call.floor())) {
                return Optional.of(car);
            }
        }
        return Optional.empty();
    }
}
