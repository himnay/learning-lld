package com.lld.parkinglot.service;

import com.lld.parkinglot.model.Ticket;
import com.lld.parkinglot.model.Vehicle;

import java.util.Objects;

/** Physical entry terminal. Many gates share one {@link ParkingLot} and run concurrently. */
public final class EntranceGate {

    private final String id;
    private final ParkingLot lot;

    public EntranceGate(String id, ParkingLot lot) {
        this.id = Objects.requireNonNull(id, "id");
        this.lot = Objects.requireNonNull(lot, "lot");
    }

    public Ticket issueTicket(Vehicle vehicle) {
        return lot.park(vehicle);
    }

    public String id() {
        return id;
    }
}
