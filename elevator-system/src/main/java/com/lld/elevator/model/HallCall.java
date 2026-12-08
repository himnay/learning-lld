package com.lld.elevator.model;

import java.util.Objects;

/** Button pressed on a floor landing: "I am on floor X and want to go UP/DOWN". */
public record HallCall(int floor, Direction direction) {

    public HallCall {
        Objects.requireNonNull(direction, "direction");
        if (direction == Direction.IDLE) {
            throw new IllegalArgumentException("A hall call must be UP or DOWN");
        }
    }
}
