package com.lld.airline.search;

import com.lld.airline.flight.CabinInventory;
import com.lld.airline.flight.FlightInventory;
import com.lld.airline.flight.FlightStatus;
import com.lld.airline.model.Cabin;

import java.time.Duration;
import java.time.Instant;
import java.util.OptionalInt;

/**
 * Whether a flight can take a party, and from which fare class (Strategy): normal sales, a waitlist's one class, and
 * rebooking after a disruption each answer differently. Called with the flight's lock held.
 */
@FunctionalInterface
public interface SeatRule {

    OptionalInt bucket(FlightInventory flight, Cabin cabin, int seats, int infants, Instant now);

    /** Normal sales: the cheapest class with room for the whole party, until the sales cutoff before departure. */
    static SeatRule sale(Duration cutoff) {
        return (flight, cabin, seats, infants, now) -> open(flight, infants, now, cutoff)
                ? flight.cabin(cabin).cheapestOpen(seats, now, flight.flight().departure())
                : OptionalInt.empty();
    }

    /** One class only, as a waitlisted booking asks for. */
    static SeatRule fareClass(char code, Duration cutoff) {
        return (flight, cabin, seats, infants, now) -> {
            CabinInventory inventory = flight.cabin(cabin);
            int index = inventory.indexOf(code);
            return open(flight, infants, now, cutoff) && index >= 0
                    && inventory.available(index, now, flight.flight().departure()) >= seats
                    ? OptionalInt.of(index) : OptionalInt.empty();
        };
    }

    /**
     * Rebooking people the airline let down: any unsold physical seat in the cabin, ignoring fare limits and
     * overbooking, held in the top class.
     */
    static SeatRule protection(Duration cutoff) {
        return (flight, cabin, seats, infants, now) -> {
            CabinInventory inventory = flight.cabin(cabin);
            return open(flight, infants, now, cutoff) && !inventory.buckets().isEmpty() && inventory.unsold() >= seats
                    ? OptionalInt.of(0) : OptionalInt.empty();
        };
    }

    private static boolean open(FlightInventory flight, int infants, Instant now, Duration cutoff) {
        return flight.status() == FlightStatus.SCHEDULED
                && now.isBefore(flight.flight().departure().minus(cutoff))
                && flight.infantRoom() >= infants;
    }
}
