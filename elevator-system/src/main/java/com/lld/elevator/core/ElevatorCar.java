package com.lld.elevator.core;

import com.lld.elevator.model.Direction;
import com.lld.elevator.model.ElevatorStatus;
import com.lld.elevator.model.HallCall;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.locks.ReentrantLock;

/**
 * One elevator car. Time is discrete: each {@link #step()} moves at most one floor or advances the
 * door timer, which makes behaviour deterministic and testable. A real controller calls
 * {@code step()} on a timer ({@link com.lld.elevator.controller.ElevatorSimulation}).
 *
 * <p>Thread-safety: buttons (other threads) and the ticker call into the car concurrently, so every
 * public method holds {@link #lock}. Listener callbacks are collected under the lock and fired after
 * unlocking, so a listener that calls back into the system cannot deadlock it.
 */
public final class ElevatorCar {

    private final int id;
    private final int minFloor;
    private final int maxFloor;
    private final int capacity;
    private final int doorOpenTicks;
    private final ReentrantLock lock = new ReentrantLock();
    private final LookStops stops;
    private final Set<HallCall> pendingHallCalls = new HashSet<>();
    private final List<ElevatorListener> listeners = new CopyOnWriteArrayList<>();

    private ElevatorStatus status = ElevatorStatus.IDLE;
    private int doorTicksLeft;
    private int load;
    private boolean emergency; // fire-service recall

    public ElevatorCar(int id, int minFloor, int maxFloor, int startFloor, int capacity, int doorOpenTicks) {
        if (minFloor >= maxFloor || startFloor < minFloor || startFloor > maxFloor) {
            throw new IllegalArgumentException("Invalid floor range");
        }
        if (capacity < 1 || doorOpenTicks < 1) {
            throw new IllegalArgumentException("capacity and doorOpenTicks must be >= 1");
        }
        this.id = id;
        this.minFloor = minFloor;
        this.maxFloor = maxFloor;
        this.capacity = capacity;
        this.doorOpenTicks = doorOpenTicks;
        this.stops = new LookStops(startFloor);
    }

    /** Assigned by the controller. Served now if the car is already here and can take it. */
    public void assignHallCall(HallCall call) {
        List<Runnable> events = new ArrayList<>();
        lock.lock();
        try {
            requireInService();
            requireFloor(call.floor());
            if (call.floor() == stops.floor() && canServeHereNow(call.direction())) {
                stops.setDirection(call.direction());
                openDoors(events);
            } else {
                stops.add(call.floor(), call.direction());
                pendingHallCalls.add(call);
            }
        } finally {
            lock.unlock();
        }
        fire(events);
    }

    /** Destination button pressed inside the car. */
    public void addCarCall(int floor) {
        List<Runnable> events = new ArrayList<>();
        lock.lock();
        try {
            requireInService();
            requireFloor(floor);
            if (floor == stops.floor() && (status == ElevatorStatus.IDLE || status == ElevatorStatus.DOORS_OPEN)) {
                openDoors(events); // already here: just (re)open the doors
            } else {
                stops.addCarStop(floor);
            }
        } finally {
            lock.unlock();
        }
        fire(events);
    }

    /** One unit of time. */
    public void step() {
        List<Runnable> events = new ArrayList<>();
        lock.lock();
        try {
            switch (status) {
                case MAINTENANCE -> {
                    // parked
                }
                case DOORS_OPEN -> closeDoorsIfDue();
                default -> travel(events);
            }
        } finally {
            lock.unlock();
        }
        fire(events);
    }

    /**
     * Ticks until this car would open its doors for {@code call}, by simulating LOOK on a copy of
     * its stops. Integer.MAX_VALUE if the car cannot serve the call.
     */
    public int estimateTicksTo(HallCall call) {
        lock.lock();
        try {
            if (status == ElevatorStatus.MAINTENANCE || emergency || call.floor() < minFloor || call.floor() > maxFloor) {
                return Integer.MAX_VALUE;
            }
            if (call.floor() == stops.floor() && canServeHereNow(call.direction())) {
                return 0;
            }
            LookStops simulation = stops.copy();
            simulation.add(call.floor(), call.direction());
            int ticks = status == ElevatorStatus.DOORS_OPEN ? doorTicksLeft : 0;
            int guard = 4 * (maxFloor - minFloor + 1);
            for (int i = 0; i < guard; i++) {
                LookStops.TickResult result = simulation.tick();
                if (!result.moved() && !result.stopped()) {
                    break;
                }
                if (result.moved()) {
                    ticks++;
                }
                if (result.stopped()) {
                    if (simulation.floor() == call.floor() && result.served().contains(call.direction())) {
                        return ticks;
                    }
                    ticks += doorOpenTicks;
                }
            }
            return Integer.MAX_VALUE;
        } finally {
            lock.unlock();
        }
    }

    /** Door-open button pressed or door sensor blocked: keep the doors open (or re-open them). */
    public void holdDoorsOpen() {
        List<Runnable> events = new ArrayList<>();
        lock.lock();
        try {
            if (status == ElevatorStatus.DOORS_OPEN) {
                doorTicksLeft = doorOpenTicks;
            } else if (status == ElevatorStatus.IDLE) {
                openDoors(events);
            }
            // moving or parked: doors only open at a floor, ignore
        } finally {
            lock.unlock();
        }
        fire(events);
    }

    /**
     * Fire-service recall: drop every call, travel to {@code lobby}, open the doors and stay there.
     * Car and hall buttons are disabled until {@link #clearEmergency()}.
     *
     * @return the hall calls that were dropped (landing buttons get reset)
     */
    public List<HallCall> emergencyRecall(int lobby) {
        List<Runnable> events = new ArrayList<>();
        List<HallCall> dropped;
        lock.lock();
        try {
            requireFloor(lobby);
            dropped = new ArrayList<>(pendingHallCalls);
            pendingHallCalls.clear();
            stops.clear();
            emergency = true;
            if (status != ElevatorStatus.MAINTENANCE) {
                if (stops.floor() == lobby) {
                    openDoors(events);
                } else {
                    stops.addCarStop(lobby);
                    if (status == ElevatorStatus.DOORS_OPEN) {
                        doorTicksLeft = 1; // close at the next tick and head to the lobby
                    }
                }
            }
        } finally {
            lock.unlock();
        }
        fire(events);
        return dropped;
    }

    public void clearEmergency() {
        lock.lock();
        try {
            emergency = false;
            if (status == ElevatorStatus.DOORS_OPEN) {
                doorTicksLeft = 1;
            }
        } finally {
            lock.unlock();
        }
    }

    /** Passengers boarding (+) or leaving (-). Above capacity the doors refuse to close. */
    public void updateLoad(int delta) {
        lock.lock();
        try {
            load = Math.max(0, load + delta);
        } finally {
            lock.unlock();
        }
    }

    /** Takes the car out of service and returns the hall calls someone else must now serve. */
    public List<HallCall> enterMaintenance() {
        lock.lock();
        try {
            List<HallCall> orphaned = new ArrayList<>(pendingHallCalls);
            pendingHallCalls.clear();
            stops.clear();
            status = ElevatorStatus.MAINTENANCE;
            return orphaned;
        } finally {
            lock.unlock();
        }
    }

    public void exitMaintenance() {
        lock.lock();
        try {
            if (status == ElevatorStatus.MAINTENANCE) {
                status = ElevatorStatus.IDLE;
            }
        } finally {
            lock.unlock();
        }
    }

    public boolean hasPendingHallCall(HallCall call) {
        lock.lock();
        try {
            return pendingHallCalls.contains(call);
        } finally {
            lock.unlock();
        }
    }

    public boolean isIdle() {
        lock.lock();
        try {
            // a parked (maintenance) car has no work either
            return (status == ElevatorStatus.IDLE || status == ElevatorStatus.MAINTENANCE) && stops.isEmpty();
        } finally {
            lock.unlock();
        }
    }

    public boolean isInService() {
        lock.lock();
        try {
            return status != ElevatorStatus.MAINTENANCE && !emergency;
        } finally {
            lock.unlock();
        }
    }

    public boolean isFull() {
        lock.lock();
        try {
            return load >= capacity;
        } finally {
            lock.unlock();
        }
    }

    public int load() {
        lock.lock();
        try {
            return load;
        } finally {
            lock.unlock();
        }
    }

    public int currentFloor() {
        lock.lock();
        try {
            return stops.floor();
        } finally {
            lock.unlock();
        }
    }

    public ElevatorStatus status() {
        lock.lock();
        try {
            return status;
        } finally {
            lock.unlock();
        }
    }

    public Direction direction() {
        lock.lock();
        try {
            return stops.direction();
        } finally {
            lock.unlock();
        }
    }

    public boolean servesFloor(int floor) {
        return floor >= minFloor && floor <= maxFloor;
    }

    public void addListener(ElevatorListener listener) {
        listeners.add(Objects.requireNonNull(listener, "listener"));
    }

    public int id() {
        return id;
    }

    // ---- internals, called with the lock held ----

    private void travel(List<Runnable> events) {
        LookStops.TickResult result = stops.tick();
        int floor = stops.floor();
        if (result.moved()) {
            status = result.travelled() == Direction.UP ? ElevatorStatus.MOVING_UP : ElevatorStatus.MOVING_DOWN;
            Direction travelled = result.travelled();
            events.add(() -> listeners.forEach(l -> l.onFloorChanged(id, floor, travelled)));
        }
        if (result.stopped()) {
            result.served().forEach(dir -> pendingHallCalls.remove(new HallCall(floor, dir)));
            openDoors(events);
        } else if (!result.moved()) {
            status = ElevatorStatus.IDLE;
        }
    }

    private void closeDoorsIfDue() {
        if (doorTicksLeft > 1) {
            doorTicksLeft--;
            return;
        }
        if (load > capacity) {
            return; // overload buzzer: doors stay open until someone steps out
        }
        if (emergency && stops.isEmpty()) {
            return; // recalled to the lobby: doors stay open for firefighters
        }
        doorTicksLeft = 0;
        status = ElevatorStatus.IDLE;
        if (stops.isEmpty()) {
            stops.setDirection(Direction.IDLE);
        }
    }

    private void openDoors(List<Runnable> events) {
        status = ElevatorStatus.DOORS_OPEN;
        doorTicksLeft = doorOpenTicks;
        int floor = stops.floor();
        events.add(() -> listeners.forEach(l -> l.onDoorsOpened(id, floor)));
    }

    /**
     * A hall call at the car's floor is served immediately only if that does not hijack the car:
     * it is idle, already heading that way, or has nothing left in its current direction.
     */
    private boolean canServeHereNow(Direction requested) {
        if (status != ElevatorStatus.IDLE && status != ElevatorStatus.DOORS_OPEN) {
            return false;
        }
        Direction current = stops.direction();
        return current == Direction.IDLE || current == requested || !stops.hasStopsAhead();
    }

    private void requireInService() {
        if (status == ElevatorStatus.MAINTENANCE) {
            throw new IllegalStateException("Car " + id + " is out of service");
        }
        if (emergency) {
            throw new IllegalStateException("Car " + id + " is in fire-service recall");
        }
    }

    private void requireFloor(int floor) {
        if (floor < minFloor || floor > maxFloor) {
            throw new IllegalArgumentException("Car " + id + " does not serve floor " + floor);
        }
    }

    private static void fire(List<Runnable> events) {
        events.forEach(Runnable::run);
    }

    @Override
    public String toString() {
        lock.lock();
        try {
            return "Car" + id + "[" + status + ", " + stops + ", load=" + load + "]";
        } finally {
            lock.unlock();
        }
    }
}
