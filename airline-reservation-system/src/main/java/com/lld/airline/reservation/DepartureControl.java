package com.lld.airline.reservation;

import com.lld.airline.ReservationException;
import com.lld.airline.flight.Flight;
import com.lld.airline.flight.FlightInventory;
import com.lld.airline.flight.FlightStatus;
import com.lld.airline.model.Cabin;
import com.lld.airline.model.Money;
import com.lld.airline.model.Passenger;
import com.lld.airline.model.PassengerType;
import com.lld.airline.model.Tier;
import com.lld.airline.network.Seat;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Iterator;
import java.util.List;
import java.util.Optional;

/**
 * The airport side of a flight: check-in, volunteers, and closing the gate, where an oversold flight is resolved.
 * A booking is the unit throughout (checked in, seated, upgraded, offloaded and rebooked together), so families are
 * never split.
 */
public final class DepartureControl {

    /** Best first: higher status, then the dearer fare, then the earlier check-in. */
    private static final Comparator<Party> PRIORITY = Comparator
            .comparing((Party party) -> party.booking().bestTier(), Comparator.reverseOrder())
            .thenComparing((Party party) -> party.segment().farePerSeat(), Comparator.reverseOrder())
            .thenComparingInt(party -> party.segment().checkInSequence);

    private record Party(Booking booking, Segment segment) {
    }

    private record Upgrade(Party party, List<Passenger> passengers, List<Seat> seats) {
    }

    private record Offload(Booking booking, int seated, double distanceKm, Instant originalArrival) {
    }

    private static final class Gate {
        final List<Booking> noShows = new ArrayList<>();
        final List<String> upgraded = new ArrayList<>();
        final List<Offload> volunteers = new ArrayList<>();
        final List<Offload> denied = new ArrayList<>();
        int boarded;
    }

    private final ReservationService reservations;

    public DepartureControl(ReservationService reservations) {
        this.reservations = reservations;
    }

    /**
     * Checks a whole booking in for one flight, between 24 hours and 45 minutes before departure. Anyone without a
     * seat gets one, side by side with the party. If the cabin is oversold and they do not all fit, the party checks
     * in without seats and the gate sorts it out. Checking in again returns the same boarding passes.
     */
    public CheckInResult checkIn(String locator, String flightId) {
        Booking booking = reservations.lookup(locator);
        return reservations.lockedBooking(booking, () -> {
            if (booking.status != BookingStatus.TICKETED) {
                throw new ReservationException(booking.status == BookingStatus.HELD || booking.status == BookingStatus.PAYMENT_PENDING
                        ? "Pay for booking " + locator + " before checking in"
                        : "Booking " + locator + " is " + booking.status.label());
            }
            Segment segment = booking.activeSegment(flightId)
                    .orElseThrow(() -> new ReservationException("Flight " + flightId + " is not in booking " + locator));
            if (segment.status == CouponStatus.CHECKED_IN) {
                return result(booking, segment);
            }
            FlightInventory flight = segment.flight;
            String number = flight.flight().number();
            Instant now = reservations.clock().instant();
            Instant departure = flight.flight().departure();
            AirlineSettings settings = reservations.settings();
            if (flight.status() != FlightStatus.SCHEDULED || segment.status != CouponStatus.OPEN
                    || !now.isBefore(departure.minus(settings.checkInCloses()))) {
                throw new ReservationException("Check-in for flight " + number + " has closed");
            }
            if (now.isBefore(departure.minus(settings.checkInOpens()))) {
                throw new ReservationException("Check-in for flight " + number + " opens at "
                        + ReservationService.TIME.format(departure.minus(settings.checkInOpens())));
            }
            reservations.seatTogether(booking, segment);
            segment.status = CouponStatus.CHECKED_IN;
            segment.checkInSequence = flight.nextCheckIn();
            CheckInResult result = result(booking, segment);
            reservations.tell(booking, result.waitingForSeats().isEmpty()
                    ? "Checked in for flight " + number
                    : "Checked in for flight " + number + "; seats for " + String.join(", ", result.waitingForSeats())
                    + " will be given at the gate");
            return result;
        });
    }

    /** Offers the party's seats if the flight turns out oversold, in exchange for a voucher and a later flight. */
    public void volunteer(String locator, String flightId) {
        Booking booking = reservations.lookup(locator);
        reservations.lockedBooking(booking, () -> {
            Segment segment = booking.activeSegment(flightId)
                    .orElseThrow(() -> new ReservationException("Flight " + flightId + " is not in booking " + locator));
            if (segment.status != CouponStatus.CHECKED_IN || !reservations.withoutSeats(booking, segment).isEmpty()
                    || segment.flight.status() != FlightStatus.SCHEDULED) {
                throw new ReservationException("Only checked-in passengers with seats can volunteer");
            }
            segment.volunteer = true;
            reservations.tell(booking, "Thank you: if flight " + segment.flight.flight().number()
                    + " is oversold, we will offer you a later flight and a voucher");
            return null;
        });
    }

    /**
     * Closes the gate. Bookings that did not check in are no-shows, and their later flights are given up. If more
     * people checked in than there are seats, the waiting parties are seated in priority order, and room is made by,
     * in turn: upgrading the best seated economy party into free business seats, taking volunteers (a voucher and a
     * later flight), and denying boarding to the lowest-priority waiting party (compensation by distance and a later
     * flight). Waitlist requests for the flight end.
     */
    public GateReport closeFlight(String flightId) {
        FlightInventory flight = reservations.catalog().flight(flightId);
        String number = flight.flight().number();
        reservations.expireHolds();
        flight.lock().lock();
        try {
            if (flight.status() != FlightStatus.SCHEDULED) {
                throw new ReservationException("Flight " + number + " is not open");
            }
            flight.status(FlightStatus.CLOSED);
        } finally {
            flight.lock().unlock();
        }
        Gate gate = reservations.lockedWithPassengers(flight, passengers -> settle(flight, passengers));
        List<FlightInventory> freed = new ArrayList<>();
        for (Booking booking : gate.noShows) {
            freed.addAll(reservations.releaseOnward(booking, flight));
        }
        Money compensation = Money.ZERO;
        for (Offload offload : gate.volunteers) {
            ReservationService.RebookOutcome outcome =
                    reservations.rebook(offload.booking(), flight, "You gave up your seat on flight " + number);
            Money voucher = reservations.settings().volunteerVoucher().times(offload.seated());
            reservations.compensate(offload.booking(), voucher,
                    "Thank you for giving up your seat on flight " + number + ": a voucher worth " + voucher);
            compensation = compensation.plus(voucher);
            if (!outcome.rebooked()) {
                reservations.cancelInvoluntarily(offload.booking(), "No later flight could take you");
            }
        }
        for (Offload offload : gate.denied) {
            ReservationService.RebookOutcome outcome =
                    reservations.rebook(offload.booking(), flight, "You were denied boarding on flight " + number);
            Duration delay = outcome.rebooked()
                    ? Duration.between(offload.originalArrival(), outcome.itinerary().arrival()) : null;
            Money amount = Compensation.deniedBoarding(offload.distanceKm(), delay).times(offload.seated());
            reservations.compensate(offload.booking(), amount,
                    "Compensation for being denied boarding on flight " + number + ": " + amount);
            compensation = compensation.plus(amount);
            if (!outcome.rebooked()) {
                reservations.cancelInvoluntarily(offload.booking(), "No later flight could take you");
            }
        }
        reservations.endWaitlist(flight, BookingStatus.EXPIRED, "Flight " + number + " has left, so its waitlist has ended");
        reservations.clearWaitlists(freed);
        return new GateReport(flight.id(), gate.boarded, List.copyOf(gate.upgraded), locators(gate.volunteers),
                locators(gate.denied), gate.noShows.stream().map(booking -> booking.locator).toList(), compensation);
    }

    private Gate settle(FlightInventory flight, List<Booking> passengers) {
        Gate gate = new Gate();
        List<Party> waiting = new ArrayList<>();
        List<Party> seated = new ArrayList<>();
        for (Booking booking : passengers) {
            Optional<Segment> found = booking.activeSegment(flight.id());
            if (found.isEmpty()) {
                continue;
            }
            Segment segment = found.get();
            if (booking.status != BookingStatus.TICKETED || segment.status != CouponStatus.CHECKED_IN) {
                segment.status = CouponStatus.NO_SHOW;
                reservations.freeSeats(booking, segment);
                gate.noShows.add(booking);
                continue;
            }
            Party party = new Party(booking, segment);
            (reservations.withoutSeats(booking, segment).isEmpty() ? seated : waiting).add(party);
        }
        waiting.sort(PRIORITY);
        while (!waiting.isEmpty()) {
            for (Iterator<Party> it = waiting.iterator(); it.hasNext(); ) {
                Party party = it.next();
                if (reservations.seatTogether(party.booking(), party.segment())) {
                    it.remove();
                    seated.add(party);
                }
            }
            if (waiting.isEmpty()) {
                break;
            }
            Party first = waiting.getFirst();
            Cabin cabin = first.segment().cabin;
            Optional<Upgrade> upgrade = upgradeFor(flight, cabin, seated);
            if (upgrade.isPresent()) {
                upgrade(flight, upgrade.get());
                gate.upgraded.add(upgrade.get().party().booking().locator);
                continue;
            }
            int needed = reservations.withoutSeats(first.booking(), first.segment()).size() - flight.freeSeats(cabin).size();
            Optional<Party> volunteer = volunteerFor(cabin, needed, seated);
            if (volunteer.isPresent()) {
                seated.remove(volunteer.get());
                gate.volunteers.add(offload(volunteer.get()));
                continue;
            }
            Party lowest = waiting.stream().filter(party -> party.segment().cabin == cabin).max(PRIORITY).orElseThrow();
            waiting.remove(lowest);
            gate.denied.add(offload(lowest));
        }
        for (Party party : seated) {
            party.segment().status = CouponStatus.FLOWN;
            gate.boarded += party.booking().passengers.size();
        }
        return gate;
    }

    /** The best seated economy party (not a volunteer) that fits side by side in the free business seats. */
    private Optional<Upgrade> upgradeFor(FlightInventory flight, Cabin cabin, List<Party> seated) {
        if (cabin != Cabin.ECONOMY || flight.cabin(Cabin.BUSINESS).buckets().isEmpty()) {
            return Optional.empty();
        }
        return seated.stream()
                .filter(party -> party.segment().cabin == Cabin.ECONOMY && !party.segment().volunteer)
                .sorted(PRIORITY)
                .map(party -> {
                    List<Passenger> passengers = reservations.seatedPassengers(party.booking(), party.segment());
                    return reservations.seatsFor(party.booking(), party.segment(), Cabin.BUSINESS, passengers)
                            .map(seats -> new Upgrade(party, passengers, seats));
                })
                .flatMap(Optional::stream)
                .findFirst();
    }

    private void upgrade(FlightInventory flight, Upgrade upgrade) {
        Booking booking = upgrade.party().booking();
        Segment segment = upgrade.party().segment();
        reservations.freeSeats(booking, segment);
        flight.cabin(segment.cabin).release(segment.bucket, segment.seated);
        segment.cabin = Cabin.BUSINESS;
        segment.bucket = 0;
        flight.cabin(Cabin.BUSINESS).sell(0, segment.seated);
        reservations.assignSeats(booking, segment, upgrade.passengers(), upgrade.seats());
        reservations.tell(booking, "Good news: you have been upgraded to Business on flight " + flight.flight().number());
    }

    /** The smallest volunteer party that covers what is needed, or else the largest; earlier check-in breaks ties. */
    private Optional<Party> volunteerFor(Cabin cabin, int needed, List<Party> seated) {
        List<Party> volunteers = seated.stream()
                .filter(party -> party.segment().volunteer && party.segment().cabin == cabin)
                .sorted(Comparator.comparingInt(party -> party.segment().checkInSequence))
                .toList();
        Optional<Party> enough = volunteers.stream().filter(party -> party.segment().seated >= needed)
                .min(Comparator.comparingInt(party -> party.segment().seated));
        return enough.isPresent() ? enough
                : volunteers.stream().reduce((best, next) -> next.segment().seated > best.segment().seated ? next : best);
    }

    /** Takes a party off the flight, remembering what its compensation depends on. */
    private Offload offload(Party party) {
        Booking booking = party.booking();
        Segment segment = party.segment();
        int end = reservations.journeyEnd(booking, booking.indexOf(segment.flight));
        Flight from = segment.flight.flight();
        Flight to = booking.segments.get(end).flight.flight();
        Offload offload = new Offload(booking, segment.seated, from.origin().distanceKm(to.destination()), to.arrival());
        reservations.release(booking, segment);
        return offload;
    }

    private CheckInResult result(Booking booking, Segment segment) {
        List<String> waiting = reservations.withoutSeats(booking, segment).stream().map(Passenger::name).toList();
        List<BoardingPass> passes = new ArrayList<>();
        if (waiting.isEmpty()) {
            LocalDate date = segment.flight.flight().date();
            int group = boardingGroup(booking, segment);
            for (Passenger passenger : booking.passengers) {
                String seat = passenger.typeOn(date) == PassengerType.INFANT ? "INF" : segment.seats.get(passenger.id());
                passes.add(new BoardingPass(booking.locator, passenger.id(), passenger.name(), segment.flight.id(), seat,
                        group, segment.checkInSequence));
            }
        }
        return new CheckInResult(booking.locator, segment.flight.id(), passes, waiting);
    }

    /** Business boards first, then gold and platinum members, then silver, then everyone else. */
    private static int boardingGroup(Booking booking, Segment segment) {
        if (segment.cabin == Cabin.BUSINESS) {
            return 1;
        }
        Tier tier = booking.bestTier();
        return tier.compareTo(Tier.GOLD) >= 0 ? 2 : tier == Tier.SILVER ? 3 : 4;
    }

    private static List<String> locators(List<Offload> offloads) {
        return offloads.stream().map(offload -> offload.booking().locator).toList();
    }
}
