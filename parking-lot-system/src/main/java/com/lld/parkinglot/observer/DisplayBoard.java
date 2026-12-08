package com.lld.parkinglot.observer;

import com.lld.parkinglot.model.ParkingFloor;
import com.lld.parkinglot.model.ParkingSpot;
import com.lld.parkinglot.model.Receipt;
import com.lld.parkinglot.model.SpotType;
import com.lld.parkinglot.model.Ticket;

import java.util.Collection;
import java.util.EnumMap;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Read model fed by events (CQRS-lite): the board keeps its own counters instead of querying the
 * floors, the same way a physical LED board would receive messages from the central server.
 */
public final class DisplayBoard implements ParkingEventListener {

    private final Map<Integer, Map<SpotType, AtomicInteger>> free = new ConcurrentHashMap<>();

    public DisplayBoard(Collection<ParkingFloor> floors) {
        for (ParkingFloor floor : floors) {
            Map<SpotType, AtomicInteger> perType = new EnumMap<>(SpotType.class);
            for (SpotType type : SpotType.values()) {
                perType.put(type, new AtomicInteger(floor.available(type)));
            }
            free.put(floor.number(), perType);
        }
    }

    @Override
    public void onVehicleParked(Ticket ticket) {
        counter(ticket.spot()).decrementAndGet();
    }

    @Override
    public void onVehicleExited(Ticket ticket, Receipt receipt) {
        if (!ticket.spot().isOutOfService()) { // a blocked bay does not become available on exit
            counter(ticket.spot()).incrementAndGet();
        }
    }

    @Override
    public void onSpotOutOfService(ParkingSpot spot, boolean wasFree) {
        if (wasFree) {
            counter(spot).decrementAndGet();
        }
    }

    @Override
    public void onSpotBackInService(ParkingSpot spot, boolean nowFree) {
        if (nowFree) {
            counter(spot).incrementAndGet();
        }
    }

    public int freeSpots(int floor, SpotType type) {
        Map<SpotType, AtomicInteger> perType = free.get(floor);
        if (perType == null) {
            throw new IllegalArgumentException("Unknown floor " + floor);
        }
        return perType.get(type).get();
    }

    public String render() {
        StringBuilder out = new StringBuilder();
        new TreeMap<>(free).forEach((floor, perType) -> {
            out.append("Floor ").append(floor);
            perType.forEach((type, count) -> out.append(" | ").append(type).append(": ").append(count.get()));
            out.append(System.lineSeparator());
        });
        return out.toString();
    }

    private AtomicInteger counter(ParkingSpot spot) {
        return free.get(spot.floor()).get(spot.type());
    }
}
