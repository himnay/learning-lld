package com.lld.airline.flight;

import com.lld.airline.ReservationException;
import com.lld.airline.network.AircraftType;
import com.lld.airline.network.Airport;

import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentSkipListMap;
import java.util.concurrent.CopyOnWriteArrayList;

/** Airports and flights, with departures indexed by airport and time so a search reads only the window it needs. */
public final class FlightCatalog {

    private final Map<String, Airport> airports = new ConcurrentHashMap<>();
    private final Map<String, FlightInventory> flights = new ConcurrentHashMap<>();
    private final Map<String, ConcurrentSkipListMap<Instant, List<FlightInventory>>> departures = new ConcurrentHashMap<>();

    public Airport addAirport(Airport airport) {
        if (airports.putIfAbsent(airport.code(), airport) != null) {
            throw new IllegalArgumentException("Airport " + airport.code() + " already exists");
        }
        return airport;
    }

    public Airport airport(String code) {
        Airport airport = airports.get(code);
        if (airport == null) {
            throw new ReservationException("Airport " + code + " not found");
        }
        return airport;
    }

    public FlightInventory addFlight(Flight flight, AircraftType aircraft, FareLadder fares, OverbookingPolicy overbooking) {
        airport(flight.origin().code());
        airport(flight.destination().code());
        FlightInventory inventory = new FlightInventory(flight, aircraft, fares, overbooking);
        if (flights.putIfAbsent(flight.id(), inventory) != null) {
            throw new IllegalArgumentException("Flight " + flight.id() + " already exists");
        }
        departures.computeIfAbsent(flight.origin().code(), code -> new ConcurrentSkipListMap<>())
                .computeIfAbsent(flight.departure(), time -> new CopyOnWriteArrayList<>())
                .add(inventory);
        return inventory;
    }

    public FlightInventory flight(String id) {
        FlightInventory flight = flights.get(id);
        if (flight == null) {
            throw new ReservationException("Flight " + id + " not found");
        }
        return flight;
    }

    /** Flights leaving {@code origin} from {@code from} (inclusive) to {@code to} (exclusive), earliest first. */
    public List<FlightInventory> departures(String origin, Instant from, Instant to) {
        ConcurrentSkipListMap<Instant, List<FlightInventory>> byTime = departures.get(origin);
        if (byTime == null || !from.isBefore(to)) {
            return List.of();
        }
        return byTime.subMap(from, true, to, false).values().stream().flatMap(List::stream).toList();
    }

    public List<FlightInventory> flights() {
        return flights.values().stream()
                .sorted(Comparator.comparing((FlightInventory flight) -> flight.flight().departure())
                        .thenComparing(FlightInventory::id))
                .toList();
    }
}
