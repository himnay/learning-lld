package com.lld.parkinglot.observer;

import com.lld.parkinglot.model.ParkingFloor;
import com.lld.parkinglot.model.Receipt;
import com.lld.parkinglot.model.Ticket;

/** Observer pattern: display boards, analytics and billing react to lot events without coupling. */
public interface ParkingEventListener {

    default void onVehicleParked(Ticket ticket) {
    }

    default void onVehicleExited(Ticket ticket, Receipt receipt) {
    }

    /** The number of free bays on this floor changed for another reason, such as maintenance. */
    default void onAvailabilityChanged(ParkingFloor floor) {
    }
}
