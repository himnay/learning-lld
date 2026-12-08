package com.lld.elevator.model;

public enum ElevatorStatus {
    /** Stationary with doors closed. May still have queued stops; starts serving them next tick. */
    IDLE,
    MOVING_UP,
    MOVING_DOWN,
    DOORS_OPEN,
    /** Out of service: ignores calls, pending hall calls are handed back to the controller. */
    MAINTENANCE
}
