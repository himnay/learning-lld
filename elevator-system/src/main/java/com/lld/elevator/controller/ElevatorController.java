package com.lld.elevator.controller;

import com.lld.elevator.core.ElevatorCar;
import com.lld.elevator.dispatch.DispatchStrategy;
import com.lld.elevator.model.Direction;
import com.lld.elevator.model.HallCall;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * Building-level controller: receives hall calls, picks a car via the {@link DispatchStrategy},
 * deduplicates repeated button presses, re-dispatches calls of cars going into maintenance, and
 * queues calls when no car can take them (all full or out of service).
 *
 * <p>Lock order is always controller, then car. Cars never call the controller while holding
 * their own lock, so there is no deadlock.
 */
public final class ElevatorController {

    private final List<ElevatorCar> cars;
    private final Map<Integer, ElevatorCar> carsById = new LinkedHashMap<>();
    private final DispatchStrategy strategy;
    private final Deque<HallCall> unassigned = new ArrayDeque<>(); // guarded by this
    private boolean fireRecall; // guarded by this

    public ElevatorController(List<ElevatorCar> cars, DispatchStrategy strategy) {
        if (cars.isEmpty()) {
            throw new IllegalArgumentException("A building needs at least one car");
        }
        this.cars = List.copyOf(cars);
        this.cars.forEach(car -> {
            if (carsById.putIfAbsent(car.id(), car) != null) {
                throw new IllegalArgumentException("Duplicate car id " + car.id());
            }
        });
        this.strategy = Objects.requireNonNull(strategy, "strategy");
    }

    /**
     * Hall button pressed. Pressing it again returns the car already assigned.
     *
     * @return the assigned car, or empty if the call was queued until a car becomes available
     */
    public synchronized Optional<ElevatorCar> requestElevator(int floor, Direction direction) {
        HallCall call = new HallCall(floor, direction);
        if (fireRecall) {
            throw new IllegalStateException("Fire recall active: hall buttons are disabled");
        }
        requireServed(floor);
        for (ElevatorCar car : cars) {
            if (car.hasPendingHallCall(call)) {
                return Optional.of(car);
            }
        }
        if (unassigned.contains(call)) {
            return Optional.empty();
        }
        Optional<ElevatorCar> assigned = dispatch(call);
        if (assigned.isEmpty()) {
            unassigned.addLast(call);
        }
        return assigned;
    }

    /** Destination button inside car {@code carId}. */
    public void selectFloor(int carId, int floor) {
        car(carId).addCarCall(floor);
    }

    /** One tick for the whole building. */
    public void step() {
        cars.forEach(ElevatorCar::step);
        retryUnassigned();
    }

    public synchronized void takeOutOfService(int carId) {
        for (HallCall orphan : car(carId).enterMaintenance()) {
            if (dispatch(orphan).isEmpty()) {
                unassigned.addLast(orphan);
            }
        }
    }

    public synchronized void returnToService(int carId) {
        car(carId).exitMaintenance();
        retryUnassigned();
    }

    /** Fire alarm: every car goes to the lobby, or as near as it can, and parks with doors open; queued calls are dropped. */
    public synchronized void activateFireRecall(int lobbyFloor) {
        requireServed(lobbyFloor);
        fireRecall = true;
        unassigned.clear();
        cars.forEach(car -> car.emergencyRecall(lobbyFloor));
    }

    public synchronized void clearFireRecall() {
        fireRecall = false;
        cars.forEach(ElevatorCar::clearEmergency);
    }

    public synchronized boolean isIdle() {
        return unassigned.isEmpty() && cars.stream().allMatch(ElevatorCar::isIdle);
    }

    public synchronized int unassignedCount() {
        return unassigned.size();
    }

    public List<ElevatorCar> cars() {
        return cars;
    }

    public ElevatorCar car(int carId) {
        ElevatorCar car = carsById.get(carId);
        if (car == null) {
            throw new IllegalArgumentException("Unknown car " + carId);
        }
        return car;
    }

    private void requireServed(int floor) {
        if (cars.stream().noneMatch(car -> car.servesFloor(floor))) {
            throw new IllegalArgumentException("No car serves floor " + floor);
        }
    }

    private synchronized void retryUnassigned() {
        int pending = unassigned.size();
        for (int i = 0; i < pending; i++) {
            HallCall call = unassigned.pollFirst();
            if (dispatch(call).isEmpty()) {
                unassigned.addLast(call);
            }
        }
    }

    /** The chosen car may have gone out of service since it was scored; then try the next best. */
    private Optional<ElevatorCar> dispatch(HallCall call) {
        List<ElevatorCar> candidates = new ArrayList<>(cars);
        while (!candidates.isEmpty()) {
            Optional<ElevatorCar> chosen = strategy.select(candidates, call);
            if (chosen.isEmpty()) {
                return Optional.empty();
            }
            try {
                chosen.get().assignHallCall(call);
                return chosen;
            } catch (IllegalStateException outOfService) {
                candidates.remove(chosen.get());
            }
        }
        return Optional.empty();
    }
}
