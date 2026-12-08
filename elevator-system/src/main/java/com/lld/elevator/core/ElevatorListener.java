package com.lld.elevator.core;

import com.lld.elevator.model.Direction;

/** Observer for floor displays, hall lanterns, logging and tests. Called outside the car lock. */
public interface ElevatorListener {

    default void onFloorChanged(int carId, int floor, Direction direction) {
    }

    default void onDoorsOpened(int carId, int floor) {
    }
}
