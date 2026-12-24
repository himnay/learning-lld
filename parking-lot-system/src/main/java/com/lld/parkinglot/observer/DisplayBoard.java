package com.lld.parkinglot.observer;

import com.lld.parkinglot.model.ParkingFloor;
import com.lld.parkinglot.model.Receipt;
import com.lld.parkinglot.model.SpotType;
import com.lld.parkinglot.model.Ticket;

import java.util.Collection;
import java.util.EnumMap;
import java.util.Map;
import java.util.TreeMap;

/**
 * Shows the free bays per floor. An event only says "look again": the board copies the floor's own count instead of
 * adding and subtracting, so a missed or late event is corrected by the next one.
 */
public final class DisplayBoard implements ParkingEventListener {

    private final Map<Integer, ParkingFloor> floors = new TreeMap<>();
    private final Map<Integer, Map<SpotType, Integer>> shown = new TreeMap<>();

    public DisplayBoard(Collection<ParkingFloor> floors) {
        for (ParkingFloor floor : floors) {
            this.floors.put(floor.number(), floor);
            onAvailabilityChanged(floor);
        }
    }

    @Override
    public void onVehicleParked(Ticket ticket) {
        onAvailabilityChanged(floors.get(ticket.spot().floor()));
    }

    @Override
    public void onVehicleExited(Ticket ticket, Receipt receipt) {
        onAvailabilityChanged(floors.get(ticket.spot().floor()));
    }

    /** Reading and showing are one step, so an older count never replaces a newer one. */
    @Override
    public synchronized void onAvailabilityChanged(ParkingFloor floor) {
        Map<SpotType, Integer> counts = new EnumMap<>(SpotType.class);
        for (SpotType type : SpotType.values()) {
            counts.put(type, floor.available(type));
        }
        shown.put(floor.number(), counts);
    }

    public synchronized int freeSpots(int floor, SpotType type) {
        Map<SpotType, Integer> counts = shown.get(floor);
        if (counts == null) {
            throw new IllegalArgumentException("Unknown floor " + floor);
        }
        return counts.get(type);
    }

    public synchronized String render() {
        StringBuilder out = new StringBuilder();
        shown.forEach((floor, counts) -> {
            out.append("Floor ").append(floor);
            counts.forEach((type, count) -> out.append(" | ").append(type).append(": ").append(count));
            out.append(System.lineSeparator());
        });
        return out.toString();
    }
}
