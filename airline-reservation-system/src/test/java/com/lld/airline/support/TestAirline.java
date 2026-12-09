package com.lld.airline.support;

import com.lld.airline.flight.FareLadder;
import com.lld.airline.flight.Flight;
import com.lld.airline.flight.FlightCatalog;
import com.lld.airline.flight.FlightInventory;
import com.lld.airline.flight.OverbookingPolicy;
import com.lld.airline.model.Cabin;
import com.lld.airline.model.Money;
import com.lld.airline.model.Tier;
import com.lld.airline.model.Traveler;
import com.lld.airline.network.AircraftType;
import com.lld.airline.network.Airport;
import com.lld.airline.reservation.AirlineSettings;
import com.lld.airline.reservation.BookingRequest;
import com.lld.airline.reservation.BookingView;
import com.lld.airline.reservation.DepartureControl;
import com.lld.airline.reservation.DisruptionService;
import com.lld.airline.reservation.ReservationService;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.SplittableRandom;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * A small airline for tests: five airports, a 14-seat aircraft (business row 1 "AB", economy rows 2-4 "AB|CD" with
 * row 3 an exit row, room for 2 lap infants), and the standard fare ladder on a 100.00 economy and 400.00 business
 * base: Y 300, M 200 (8 seats), K 140 (5 seats, 7 days ahead), Q 100 (2 seats, 14 days ahead); J 400, C 280.
 */
public final class TestAirline {

    public static final Instant START = Instant.parse("2026-12-01T00:00:00Z");
    public static final LocalDate DAY = LocalDate.of(2026, 12, 20);
    public static final Money ANY_PRICE = Money.of("100000.00");

    public final MutableClock clock = new MutableClock(START);
    public final FlightCatalog catalog = new FlightCatalog();
    public final FakePayments payments = new FakePayments();
    public final RecordingNotifier notifier = new RecordingNotifier();
    public final ReservationService reservations;
    public final DepartureControl departures;
    public final DisruptionService disruptions;
    public final Airport sfo;
    public final Airport ord;
    public final Airport jfk;
    public final Airport bos;
    public final Airport lhr;
    private final AtomicInteger keys = new AtomicInteger();

    public TestAirline() {
        this(AirlineSettings.defaults());
    }

    public TestAirline(AirlineSettings settings) {
        sfo = catalog.addAirport(new Airport("SFO", "San Francisco", ZoneId.of("America/Los_Angeles"), Duration.ofMinutes(60), 37.6213, -122.3790));
        ord = catalog.addAirport(new Airport("ORD", "Chicago", ZoneId.of("America/Chicago"), Duration.ofMinutes(50), 41.9742, -87.9073));
        jfk = catalog.addAirport(new Airport("JFK", "New York", ZoneId.of("America/New_York"), Duration.ofMinutes(60), 40.6413, -73.7781));
        bos = catalog.addAirport(new Airport("BOS", "Boston", ZoneId.of("America/New_York"), Duration.ofMinutes(45), 42.3656, -71.0096));
        lhr = catalog.addAirport(new Airport("LHR", "London", ZoneId.of("Europe/London"), Duration.ofMinutes(90), 51.4700, -0.4543));
        reservations = new ReservationService(catalog, settings, clock, payments, notifier, new SplittableRandom(7));
        departures = new DepartureControl(reservations);
        disruptions = new DisruptionService(reservations);
    }

    public static AircraftType tiny() {
        return AircraftType.builder("Tiny")
                .cabin(Cabin.BUSINESS, 1, 1, "AB")
                .cabin(Cabin.ECONOMY, 2, 4, "AB|CD")
                .exitRows(3)
                .infantLimit(2)
                .build();
    }

    /** A flight on the test aircraft, no overbooking, leaving at a local time on {@link #DAY}. */
    public String flight(String number, Airport from, Airport to, String localTime, Duration duration) {
        return flight(number, from, to, DAY.atTime(java.time.LocalTime.parse(localTime)), duration, tiny(), OverbookingPolicy.none());
    }

    public String flight(String number, Airport from, Airport to, LocalDateTime departure, Duration duration,
                         AircraftType aircraft, OverbookingPolicy overbooking) {
        FlightInventory inventory = catalog.addFlight(Flight.of(number, from, to, departure, duration), aircraft,
                FareLadder.standard(Money.of("100.00"), Money.of("400.00")), overbooking);
        return inventory.id();
    }

    public static Traveler adult(String name) {
        return new Traveler(name, LocalDate.of(1990, 1, 1), Tier.NONE);
    }

    public static Traveler adult(String name, Tier tier) {
        return new Traveler(name, LocalDate.of(1985, 5, 5), tier);
    }

    public static Traveler child(String name) {
        return new Traveler(name, LocalDate.of(2018, 6, 1), Tier.NONE);
    }

    public static Traveler infant(String name) {
        return new Traveler(name, LocalDate.of(2026, 1, 15), Tier.NONE);
    }

    /** Books at whatever the trip costs now. */
    public BookingView book(Cabin cabin, List<Traveler> travellers, String... flightIds) {
        return reservations.book(new BookingRequest("key-" + keys.incrementAndGet(), List.of(flightIds), cabin, travellers, ANY_PRICE));
    }

    public BookingView book(List<Traveler> travellers, String... flightIds) {
        return book(Cabin.ECONOMY, travellers, flightIds);
    }

    public BookingView bookAndPay(List<Traveler> travellers, String... flightIds) {
        return reservations.pay(book(travellers, flightIds).locator());
    }

    public BookingView bookAndPay(Cabin cabin, List<Traveler> travellers, String... flightIds) {
        return reservations.pay(book(cabin, travellers, flightIds).locator());
    }

    /** Moves the clock to a local time on a date at an airport. */
    public void at(Airport airport, LocalDateTime local) {
        clock.set(local.atZone(airport.zone()).toInstant());
    }

    public void before(String flightId, Duration duration) {
        clock.set(catalog.flight(flightId).flight().departure().minus(duration));
    }
}
