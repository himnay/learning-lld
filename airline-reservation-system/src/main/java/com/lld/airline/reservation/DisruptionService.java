package com.lld.airline.reservation;

import com.lld.airline.ReservationException;
import com.lld.airline.flight.FlightInventory;
import com.lld.airline.flight.FlightStatus;
import com.lld.airline.model.Cabin;
import com.lld.airline.network.AircraftType;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

/** Irregular operations: cancelled flights and aircraft changes. */
public final class DisruptionService {

    private final ReservationService reservations;

    public DisruptionService(ReservationService reservations) {
        this.reservations = reservations;
    }

    /**
     * Cancels a flight and moves everyone on it to the soonest-arriving alternative in the same cabin, using any
     * unsold seat whatever its fare class. The best customers go first (status, then business, then who booked
     * first), because they get the scarce seats. The rest of each journey is rerouted if needed; anyone who cannot be
     * moved gets a full refund. Waitlist requests for the flight end.
     */
    public DisruptionReport cancelFlight(String flightId, String reason) {
        FlightInventory flight = reservations.catalog().flight(flightId);
        Set<String> onBoard;
        flight.lock().lock();
        try {
            if (flight.status() != FlightStatus.SCHEDULED) {
                throw new ReservationException("Flight " + flight.flight().number() + " is not scheduled");
            }
            flight.status(FlightStatus.CANCELLED);
            onBoard = Set.copyOf(flight.bookings());
        } finally {
            flight.lock().unlock();
        }
        String message = "Flight " + flight.flight().number() + " is cancelled (" + reason + ")";
        Map<Booking, Cabin> cabins = new HashMap<>();
        for (String locator : onBoard) {
            Booking booking = reservations.lookup(locator);
            cabins.put(booking, reservations.read(booking, () ->
                    booking.activeSegment(flight.id()).map(segment -> segment.cabin).orElse(Cabin.ECONOMY)));
        }
        List<Booking> order = cabins.keySet().stream()
                .sorted(Comparator.comparing(Booking::bestTier, Comparator.reverseOrder())
                        .thenComparing(cabins::get)
                        .thenComparing((Booking booking) -> booking.createdAt)
                        .thenComparingLong(booking -> booking.sequence))
                .toList();
        List<String> rebooked = new ArrayList<>();
        List<String> refunded = new ArrayList<>();
        for (Booking booking : order) {
            ReservationService.RebookOutcome outcome = reservations.rebook(booking, flight, message);
            if (outcome.rebooked()) {
                rebooked.add(booking.locator);
            } else if (outcome.affected()) {
                reservations.cancelInvoluntarily(booking, message + ", and no other flight could take you");
                refunded.add(booking.locator);
            }
        }
        List<String> ended = reservations.endWaitlist(flight, BookingStatus.CANCELLED, message);
        return new DisruptionReport(flight.id(), rebooked, refunded, ended);
    }

    /**
     * Puts a different aircraft on a flight. Capacity and overbooking limits follow the new seat map. Whoever held a
     * seat that no longer exists, or is now in an exit row, loses it: checked-in parties get new seats together if
     * they fit, the others choose again or get seats at check-in. A bigger aircraft may clear the waitlist. Returns
     * the bookings that lost seats.
     */
    public List<String> changeAircraft(String flightId, AircraftType replacement) {
        FlightInventory flight = reservations.catalog().flight(flightId);
        String number = flight.flight().number();
        List<String> affected = reservations.lockedWithPassengers(flight, passengers -> {
            if (flight.status() != FlightStatus.SCHEDULED) {
                throw new ReservationException("Flight " + number + " is not scheduled");
            }
            Map<String, Booking> byLocator = passengers.stream()
                    .collect(Collectors.toMap(booking -> booking.locator, Function.identity()));
            Set<Booking> touched = new LinkedHashSet<>();
            flight.changeAircraft(replacement).forEach((seat, holder) -> {
                String[] parts = holder.split("/");
                Booking booking = byLocator.get(parts[0]);
                booking.activeSegment(flight.id()).ifPresent(segment -> segment.seats.remove(parts[1]));
                touched.add(booking);
            });
            for (Booking booking : touched) {
                Segment segment = booking.activeSegment(flight.id()).orElseThrow();
                boolean reseated = segment.status == CouponStatus.CHECKED_IN && reservations.seatTogether(booking, segment);
                reservations.tell(booking, "Flight " + number + " now uses a " + replacement.name()
                        + (reseated ? "; your new seats are " + String.join(", ", segment.seats.values())
                        : "; please choose your seats again"));
            }
            return touched.stream().map(booking -> booking.locator).sorted().toList();
        });
        reservations.clearWaitlists(List.of(flight));
        return affected;
    }
}
