package com.lld.airline.flight;

import com.lld.airline.model.Cabin;
import com.lld.airline.network.AircraftType;
import com.lld.airline.network.Seat;

import java.util.Collections;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Everything that changes about one flight: its status, aircraft, seats sold by cabin and class, the seat map, lap
 * infants, and which bookings hold seats (the passenger list). One lock guards it all; every change below must hold
 * it, and the methods check that.
 */
public final class FlightInventory {

    private final Flight flight;
    private final OverbookingPolicy overbooking;
    private final ReentrantLock lock = new ReentrantLock();
    private final Map<Cabin, CabinInventory> cabins = new EnumMap<>(Cabin.class);
    private final Map<String, String> seatHolders = new HashMap<>();
    private final Set<String> bookings = new TreeSet<>();
    private AircraftType aircraft;
    private volatile FlightStatus status = FlightStatus.SCHEDULED;
    private int infants;
    private int checkIns;

    public FlightInventory(Flight flight, AircraftType aircraft, FareLadder fares, OverbookingPolicy overbooking) {
        this.flight = flight;
        this.aircraft = aircraft;
        this.overbooking = overbooking;
        for (Cabin cabin : Cabin.values()) {
            int capacity = aircraft.capacity(cabin);
            cabins.put(cabin, new CabinInventory(cabin, fares.cabin(cabin), capacity, overbooking.authorized(capacity)));
        }
    }

    public Flight flight() {
        return flight;
    }

    public String id() {
        return flight.id();
    }

    public ReentrantLock lock() {
        return lock;
    }

    public FlightStatus status() {
        return status;
    }

    public void status(FlightStatus status) {
        guard();
        this.status = status;
    }

    public AircraftType aircraft() {
        return aircraft;
    }

    public CabinInventory cabin(Cabin cabin) {
        return cabins.get(cabin);
    }

    public Optional<String> seatHolder(String seat) {
        return Optional.ofNullable(seatHolders.get(seat));
    }

    /** Seat code to holder ("LOCATOR/P1"). */
    public Map<String, String> seatHolders() {
        return Collections.unmodifiableMap(seatHolders);
    }

    public List<Seat> freeSeats(Cabin cabin) {
        return aircraft.seats(cabin).stream().filter(seat -> !seatHolders.containsKey(seat.code())).toList();
    }

    public void assignSeat(String seat, String holder) {
        guard();
        if (seatHolders.putIfAbsent(seat, holder) != null) {
            throw new IllegalStateException("Seat " + seat + " is taken");
        }
    }

    public void freeSeat(String seat, String holder) {
        guard();
        seatHolders.remove(seat, holder);
    }

    public int infants() {
        return infants;
    }

    public int infantRoom() {
        return aircraft.infantLimit() - infants;
    }

    public void addInfants(int count) {
        guard();
        infants += count;
    }

    public void removeInfants(int count) {
        guard();
        infants -= count;
    }

    /** Locators of the bookings holding seats on this flight. */
    public Set<String> bookings() {
        return Collections.unmodifiableSet(bookings);
    }

    public void addBooking(String locator) {
        guard();
        bookings.add(locator);
    }

    public void removeBooking(String locator) {
        guard();
        bookings.remove(locator);
    }

    /** The next check-in sequence number; earlier check-ins keep their seats if the flight is oversold. */
    public int nextCheckIn() {
        guard();
        return ++checkIns;
    }

    /**
     * Puts another aircraft on the flight: capacities and overbooking limits follow it, and holders of seats that no
     * longer exist, or are now in another cabin or a new exit row, lose them. Returns the lost seats and their holders.
     */
    public Map<String, String> changeAircraft(AircraftType replacement) {
        guard();
        Map<String, String> lost = new LinkedHashMap<>();
        for (Map.Entry<String, String> entry : List.copyOf(seatHolders.entrySet())) {
            Seat before = aircraft.seat(entry.getKey()).orElseThrow();
            Optional<Seat> after = replacement.seat(entry.getKey());
            if (after.isEmpty() || after.get().cabin() != before.cabin() || (after.get().exitRow() && !before.exitRow())) {
                lost.put(entry.getKey(), entry.getValue());
                seatHolders.remove(entry.getKey());
            }
        }
        aircraft = replacement;
        for (Cabin cabin : Cabin.values()) {
            int capacity = replacement.capacity(cabin);
            cabins.get(cabin).resize(capacity, overbooking.authorized(capacity));
        }
        return lost;
    }

    private void guard() {
        if (!lock.isHeldByCurrentThread()) {
            throw new IllegalStateException("Hold the lock of flight " + id() + " to change it");
        }
    }
}
