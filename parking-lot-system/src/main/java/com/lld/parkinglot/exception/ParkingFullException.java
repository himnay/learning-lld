package com.lld.parkinglot.exception;

import com.lld.parkinglot.model.VehicleType;

public final class ParkingFullException extends ParkingException {

    public ParkingFullException(VehicleType type) {
        super("No free spot for vehicle type " + type);
    }
}
