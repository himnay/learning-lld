package com.lld.airline.reservation;

import com.lld.airline.ReservationException;
import com.lld.airline.flight.FlightInventory;
import com.lld.airline.model.Money;
import com.lld.airline.model.Passenger;
import com.lld.airline.model.Tier;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.locks.ReentrantLock;

/** A booking (PNR). Everything but the status is read and changed only under {@link #lock}. */
final class Booking {

    final String locator;
    final ReentrantLock lock = new ReentrantLock();
    final List<Passenger> passengers;
    final Instant createdAt;
    final long sequence;
    final List<Segment> segments = new ArrayList<>();
    final Map<String, String> tickets = new LinkedHashMap<>();
    final List<String> history = new ArrayList<>();
    volatile BookingStatus status;
    Instant holdUntil;
    Instant waitlistedAt;
    Money total = Money.ZERO;
    Money paid = Money.ZERO;
    Money refunded = Money.ZERO;
    Money compensation = Money.ZERO;
    int paymentAttempts;
    String paymentReference;
    /** The key and amount of the latest charge, reused if its outcome is unknown so it can never charge twice. */
    String paymentKey;
    Money paymentAmount;
    /** The provider did not answer the latest charge; it is retried with the same key. Read by the sweeper. */
    volatile boolean paymentInDoubt;

    Booking(String locator, List<Passenger> passengers, Instant createdAt, long sequence) {
        this.locator = locator;
        this.passengers = List.copyOf(passengers);
        this.createdAt = createdAt;
        this.sequence = sequence;
    }

    Tier bestTier() {
        return passengers.stream().map(Passenger::tier).max(Comparator.naturalOrder()).orElse(Tier.NONE);
    }

    Passenger passenger(String id) {
        return passengers.stream().filter(passenger -> passenger.id().equals(id)).findFirst()
                .orElseThrow(() -> new ReservationException("Passenger " + id + " is not in booking " + locator));
    }

    Optional<Segment> activeSegment(String flightId) {
        return segments.stream().filter(segment -> segment.active && segment.flight.id().equals(flightId)).findFirst();
    }

    int indexOf(FlightInventory flight) {
        for (int i = 0; i < segments.size(); i++) {
            if (segments.get(i).flight == flight) {
                return i;
            }
        }
        return -1;
    }

    List<FlightInventory> flights() {
        return segments.stream().map(segment -> segment.flight).toList();
    }

    Instant firstDeparture() {
        return segments.getFirst().flight.flight().departure();
    }

    void note(String message) {
        history.add(message);
    }
}
