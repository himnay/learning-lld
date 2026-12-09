package com.lld.airline.search;

import com.lld.airline.ReservationException;
import com.lld.airline.flight.CabinInventory;
import com.lld.airline.flight.FareBucket;
import com.lld.airline.flight.Flight;
import com.lld.airline.flight.FlightCatalog;
import com.lld.airline.flight.FlightInventory;
import com.lld.airline.flight.Pricing;
import com.lld.airline.model.Cabin;
import com.lld.airline.model.Money;
import com.lld.airline.model.Passenger;
import com.lld.airline.model.PassengerType;
import com.lld.airline.network.Airport;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;

/**
 * Finds trips by walking the schedule as a time-dependent graph: from each departure in the window, it follows
 * flights that leave the landing airport no sooner than its minimum connection time and no later than the longest
 * layover, never revisiting an airport, up to the stop and journey-time limits. Every flight is checked for the
 * party under a {@link SeatRule} and priced as it is reached, so sold-out flights prune the walk early.
 */
public final class ConnectionSearch {

    /** Cheapest first, then shortest, then earliest. */
    public static final Comparator<Itinerary> CHEAPEST = Comparator.comparing(Itinerary::total)
            .thenComparing(Itinerary::duration)
            .thenComparing(Itinerary::departure);

    /** Soonest arrival first, then fewest stops, then cheapest: what matters when rebooking. */
    public static final Comparator<Itinerary> EARLIEST_ARRIVAL = Comparator.comparing(Itinerary::arrival)
            .thenComparingInt(Itinerary::stops)
            .thenComparing(Itinerary::total);

    private final FlightCatalog catalog;
    private final Pricing pricing;
    private final SearchLimits limits;
    private final Clock clock;

    public ConnectionSearch(FlightCatalog catalog, Pricing pricing, SearchLimits limits, Clock clock) {
        this.catalog = catalog;
        this.pricing = pricing;
        this.limits = limits;
        this.clock = clock;
    }

    /** Trips leaving on a local date at the origin, cheapest first. */
    public List<Itinerary> search(String origin, String destination, LocalDate date, Cabin cabin,
                                  List<Passenger> party, SeatRule rule) {
        Airport from = catalog.airport(origin);
        Airport to = catalog.airport(destination);
        if (from.equals(to)) {
            throw new ReservationException("The origin and destination must differ");
        }
        Passenger.checkParty(party, date);
        return search(from, to, date.atStartOfDay(from.zone()).toInstant(),
                date.plusDays(1).atStartOfDay(from.zone()).toInstant(), cabin, party, rule);
    }

    /** Trips whose first flight leaves in [from, to), cheapest first. */
    public List<Itinerary> search(Airport origin, Airport destination, Instant from, Instant to, Cabin cabin,
                                  List<Passenger> party, SeatRule rule) {
        List<Itinerary> found = new ArrayList<>();
        Set<String> visited = new HashSet<>(Set.of(origin.code()));
        for (FlightInventory first : catalog.departures(origin.code(), from, to)) {
            explore(new ArrayList<>(), visited, first, destination, cabin, party, rule, found);
        }
        found.sort(CHEAPEST);
        return found;
    }

    private void explore(List<PricedLeg> path, Set<String> visited, FlightInventory next, Airport destination,
                         Cabin cabin, List<Passenger> party, SeatRule rule, List<Itinerary> found) {
        Flight flight = next.flight();
        if (visited.contains(flight.destination().code())) {
            return;
        }
        if (!path.isEmpty() && Duration.between(path.getFirst().flight().departure(), flight.arrival())
                .compareTo(limits.maxJourney()) > 0) {
            return;
        }
        Optional<PricedLeg> leg = offer(next, cabin, party, rule);
        if (leg.isEmpty()) {
            return;
        }
        path.add(leg.get());
        try {
            if (flight.destination().equals(destination)) {
                found.add(itinerary(path, party));
                return;
            }
            if (path.size() > limits.maxStops()) {
                return;
            }
            visited.add(flight.destination().code());
            try {
                Instant earliest = flight.arrival().plus(flight.destination().minimumConnection());
                Instant latest = flight.arrival().plus(limits.maxLayover());
                for (FlightInventory onward : catalog.departures(flight.destination().code(), earliest, latest.plusNanos(1))) {
                    explore(path, visited, onward, destination, cabin, party, rule, found);
                }
            } finally {
                visited.remove(flight.destination().code());
            }
        } finally {
            path.removeLast();
        }
    }

    /** The class and fare the party would get on this flight under the rule, if it can fly at all. */
    public Optional<PricedLeg> offer(FlightInventory flight, Cabin cabin, List<Passenger> party, SeatRule rule) {
        LocalDate date = flight.flight().date();
        int seats = (int) party.stream().filter(passenger -> passenger.typeOn(date).needsSeat()).count();
        int infants = party.size() - seats;
        flight.lock().lock();
        try {
            Instant now = clock.instant();
            OptionalInt index = rule.bucket(flight, cabin, seats, infants, now);
            if (index.isEmpty()) {
                return Optional.empty();
            }
            CabinInventory inventory = flight.cabin(cabin);
            FareBucket bucket = inventory.buckets().get(index.getAsInt());
            return Optional.of(new PricedLeg(flight.flight(), cabin, bucket.code(),
                    inventory.available(index.getAsInt(), now, flight.flight().departure()), bucket.price(),
                    bucket.refundable()));
        } finally {
            flight.lock().unlock();
        }
    }

    /** Prices the legs for the party: each traveller's type is decided by their age on the day of each flight. */
    public Itinerary itinerary(List<PricedLeg> legs, List<Passenger> party) {
        Money base = Money.ZERO;
        Money taxes = Money.ZERO;
        for (PricedLeg leg : legs) {
            for (Passenger passenger : party) {
                PassengerType type = passenger.typeOn(leg.flight().date());
                base = base.plus(pricing.fare(leg.adultFare(), type));
                taxes = taxes.plus(pricing.tax(type));
            }
        }
        return new Itinerary(legs, base, taxes);
    }

    /** The options no other option beats on price, journey time and stops at once (the Pareto front), cheapest first. */
    public static List<Itinerary> bestOptions(List<Itinerary> options) {
        return options.stream()
                .filter(option -> options.stream().noneMatch(other -> other.dominates(option)))
                .sorted(CHEAPEST)
                .toList();
    }
}
