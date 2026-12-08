package com.lld.elevator.core;

import com.lld.elevator.model.Direction;

import java.util.EnumSet;
import java.util.NavigableSet;
import java.util.Set;
import java.util.TreeSet;

/**
 * Pure LOOK (elevator) scheduling state: current floor, travel direction and two ordered stop
 * sets. Not thread-safe; owned by one {@link ElevatorCar} under its lock.
 *
 * <p>The same {@link #tick()} drives the real car and the dispatcher's ETA simulation (on a
 * {@link #copy()}), so estimates always follow the car's actual route.
 *
 * <p>Rules:
 * <ul>
 *   <li>{@code upStops}: floors to stop at while travelling up (car calls above, UP hall calls).</li>
 *   <li>{@code downStops}: floors to stop at while travelling down.</li>
 *   <li>Keep going while there is any stop ahead; reverse only when nothing is left ahead.</li>
 *   <li>Moving up, stop at f if f is an up-stop, or a down-stop with nothing above it (turning point).</li>
 * </ul>
 */
public final class LookStops {

    /** Outcome of one tick of travel. */
    public record TickResult(boolean moved, boolean stopped, Direction travelled, Set<Direction> served) {
        static final TickResult IDLE = new TickResult(false, false, Direction.IDLE, Set.of());
    }

    private int floor;
    private Direction direction = Direction.IDLE;
    private final NavigableSet<Integer> upStops = new TreeSet<>();
    private final NavigableSet<Integer> downStops = new TreeSet<>();

    public LookStops(int floor) {
        this.floor = floor;
    }

    public LookStops copy() {
        LookStops copy = new LookStops(floor);
        copy.direction = direction;
        copy.upStops.addAll(upStops);
        copy.downStops.addAll(downStops);
        return copy;
    }

    /** Stop to be served while travelling in {@code dir} (hall calls). */
    public void add(int target, Direction dir) {
        (dir == Direction.UP ? upStops : downStops).add(target);
    }

    /** Destination chosen inside the car: served in whichever direction leads there. */
    public void addCarStop(int target) {
        if (target > floor) {
            upStops.add(target);
        } else if (target < floor) {
            downStops.add(target);
        } else {
            // Passing this floor right now: too late to brake, catch it on the way back.
            (direction == Direction.DOWN ? upStops : downStops).add(target);
        }
    }

    /** One tick of LOOK travel. */
    public TickResult tick() {
        if (direction == Direction.IDLE && hasStopAtCurrentFloor()) {
            return new TickResult(false, true, Direction.IDLE, serveHere());
        }
        Direction next = nextDirection();
        if (next == Direction.IDLE) {
            direction = Direction.IDLE;
            return TickResult.IDLE;
        }
        direction = next;
        floor += next == Direction.UP ? 1 : -1;
        if (shouldStopHere()) {
            return new TickResult(true, true, next, serveHere());
        }
        return new TickResult(true, false, next, Set.of());
    }

    Direction nextDirection() {
        boolean above = hasStopsAbove();
        boolean below = hasStopsBelow();
        return switch (direction) {
            case UP -> above ? Direction.UP : below ? Direction.DOWN : Direction.IDLE;
            case DOWN -> below ? Direction.DOWN : above ? Direction.UP : Direction.IDLE;
            case IDLE -> {
                if (above && below) {
                    yield nearestAbove() - floor <= floor - nearestBelow() ? Direction.UP : Direction.DOWN;
                }
                yield above ? Direction.UP : below ? Direction.DOWN : Direction.IDLE;
            }
        };
    }

    private boolean shouldStopHere() {
        return switch (direction) {
            case UP -> upStops.contains(floor) || (downStops.contains(floor) && !hasStopsAbove());
            case DOWN -> downStops.contains(floor) || (upStops.contains(floor) && !hasStopsBelow());
            case IDLE -> hasStopAtCurrentFloor();
        };
    }

    /** Removes the stops satisfied by stopping here and returns the directions served. */
    private Set<Direction> serveHere() {
        Set<Direction> served = EnumSet.noneOf(Direction.class);
        switch (direction) {
            case UP -> {
                if (upStops.remove(floor)) {
                    served.add(Direction.UP);
                }
                if (!hasStopsAbove() && downStops.remove(floor)) {
                    served.add(Direction.DOWN);
                    direction = Direction.DOWN; // turning point: lantern now shows DOWN
                }
            }
            case DOWN -> {
                if (downStops.remove(floor)) {
                    served.add(Direction.DOWN);
                }
                if (!hasStopsBelow() && upStops.remove(floor)) {
                    served.add(Direction.UP);
                    direction = Direction.UP;
                }
            }
            case IDLE -> {
                if (upStops.remove(floor)) {
                    served.add(Direction.UP);
                }
                if (downStops.remove(floor)) {
                    served.add(Direction.DOWN);
                }
            }
        }
        return served;
    }

    public boolean hasStopsAbove() {
        return upStops.higher(floor) != null || downStops.higher(floor) != null;
    }

    public boolean hasStopsBelow() {
        return upStops.lower(floor) != null || downStops.lower(floor) != null;
    }

    public boolean hasStopAtCurrentFloor() {
        return upStops.contains(floor) || downStops.contains(floor);
    }

    /** True if there is still work in the current travel direction. */
    public boolean hasStopsAhead() {
        return switch (direction) {
            case UP -> hasStopsAbove();
            case DOWN -> hasStopsBelow();
            case IDLE -> false;
        };
    }

    public boolean isEmpty() {
        return upStops.isEmpty() && downStops.isEmpty();
    }

    public void clear() {
        upStops.clear();
        downStops.clear();
        direction = Direction.IDLE;
    }

    public void setDirection(Direction direction) {
        this.direction = direction;
    }

    public int floor() {
        return floor;
    }

    public Direction direction() {
        return direction;
    }

    private int nearestAbove() {
        Integer up = upStops.higher(floor);
        Integer down = downStops.higher(floor);
        return up == null ? down : down == null ? up : Math.min(up, down);
    }

    private int nearestBelow() {
        Integer up = upStops.lower(floor);
        Integer down = downStops.lower(floor);
        return up == null ? down : down == null ? up : Math.max(up, down);
    }

    @Override
    public String toString() {
        return "floor=" + floor + " dir=" + direction + " up=" + upStops + " down=" + downStops;
    }
}
