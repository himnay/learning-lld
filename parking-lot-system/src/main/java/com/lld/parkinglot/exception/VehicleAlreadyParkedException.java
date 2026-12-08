package com.lld.parkinglot.exception;

public final class VehicleAlreadyParkedException extends ParkingException {

    public VehicleAlreadyParkedException(String licensePlate) {
        super("Vehicle " + licensePlate + " is already inside the lot");
    }
}
