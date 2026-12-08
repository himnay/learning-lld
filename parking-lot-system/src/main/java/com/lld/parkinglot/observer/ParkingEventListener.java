package com.lld.parkinglot.observer;

import com.lld.parkinglot.model.ParkingSpot;
import com.lld.parkinglot.model.Receipt;
import com.lld.parkinglot.model.Ticket;

/** Observer pattern: display boards, analytics and billing react to lot events without coupling. */
public interface ParkingEventListener {

    default void onVehicleParked(Ticket ticket) {
    }

    default void onVehicleExited(Ticket ticket, Receipt receipt) {
    }

    /** @param wasFree true if the bay left the free pool right away (it was empty). */
    default void onSpotOutOfService(ParkingSpot spot, boolean wasFree) {
    }

    /** @param nowFree true if the bay went straight back into the free pool. */
    default void onSpotBackInService(ParkingSpot spot, boolean nowFree) {
    }
}
