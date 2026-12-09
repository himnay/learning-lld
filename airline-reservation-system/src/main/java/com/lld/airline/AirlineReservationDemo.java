package com.lld.airline;

import com.lld.airline.flight.BucketAvailability;
import com.lld.airline.flight.FareLadder;
import com.lld.airline.flight.Flight;
import com.lld.airline.flight.FlightCatalog;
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
import com.lld.airline.reservation.CheckInResult;
import com.lld.airline.reservation.DepartureControl;
import com.lld.airline.reservation.DisruptionReport;
import com.lld.airline.reservation.DisruptionService;
import com.lld.airline.reservation.GateReport;
import com.lld.airline.reservation.Notifier;
import com.lld.airline.reservation.PaymentGateway;
import com.lld.airline.reservation.PaymentResult;
import com.lld.airline.reservation.ReservationService;
import com.lld.airline.reservation.TicketNumbers;
import com.lld.airline.search.ConnectionSearch;
import com.lld.airline.search.Itinerary;
import com.lld.airline.search.SearchRequest;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.SplittableRandom;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.IntConsumer;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

/**
 * A walk through the airline: time zones, nested fare classes, connections, atomic booking, holds and payment, seats,
 * waitlists, overbooking at the gate, cancellations, aircraft swaps and refunds.
 */
public final class AirlineReservationDemo {

    private static final LocalDate DAY = LocalDate.of(2026, 12, 20);
    private static final LocalDate NEXT_DAY = DAY.plusDays(1);
    private static final Money ANY_PRICE = Money.of("100000.00");
    private static final DateTimeFormatter LOCAL = DateTimeFormatter.ofPattern("EEE d MMM HH:mm", Locale.ENGLISH);
    private static final DateTimeFormatter UTC =
            DateTimeFormatter.ofPattern("d MMM HH:mm 'UTC'", Locale.ENGLISH).withZone(ZoneOffset.UTC);

    private final DemoClock clock = new DemoClock(Instant.parse("2026-12-01T00:00:00Z"));
    private final FlightCatalog catalog = new FlightCatalog();
    private final DemoPayments payments = new DemoPayments();
    private final DemoNotifier notifier = new DemoNotifier();
    private final ReservationService reservations =
            new ReservationService(catalog, AirlineSettings.defaults(), clock, payments, notifier, new SplittableRandom(2026));
    private final DepartureControl departures = new DepartureControl(reservations);
    private final DisruptionService disruptions = new DisruptionService(reservations);
    private final Map<String, String> names = new ConcurrentHashMap<>();
    private final AtomicInteger keys = new AtomicInteger();

    private final Airport sfo = airport("SFO", "San Francisco", "America/Los_Angeles", 60, 37.6213, -122.3790);
    private final Airport lax = airport("LAX", "Los Angeles", "America/Los_Angeles", 90, 33.9416, -118.4085);
    private final Airport ord = airport("ORD", "Chicago", "America/Chicago", 50, 41.9742, -87.9073);
    private final Airport jfk = airport("JFK", "New York", "America/New_York", 60, 40.6413, -73.7781);
    private final Airport bos = airport("BOS", "Boston", "America/New_York", 45, 42.3656, -71.0096);
    private final Airport lhr = airport("LHR", "London", "Europe/London", 90, 51.4700, -0.4543);
    private final Airport syd = airport("SYD", "Sydney", "Australia/Sydney", 60, -33.9399, 151.1753);

    private final String f901 = flight("901", syd, lax, DAY.atTime(10, 0), minutes(13 * 60 + 45), regional(), "700.00");
    private final String f111Soon = flight("111", lax, sfo, LocalDate.of(2026, 12, 5).atTime(9, 0), minutes(90), regional(), "80.00");
    private final String f111Week = flight("111", lax, sfo, LocalDate.of(2026, 12, 10).atTime(9, 0), minutes(90), regional(), "80.00");
    private final String f111 = flight("111", lax, sfo, DAY.atTime(9, 0), minutes(90), regional(), "80.00");
    private final String f101 = flight("101", sfo, jfk, DAY.atTime(8, 0), minutes(330), regional(), "180.00");
    private final String f201 = flight("201", sfo, ord, DAY.atTime(7, 0), minutes(240), regional(), "60.00");
    private final String f202 = flight("202", ord, jfk, DAY.atTime(14, 30), minutes(120), regional(), "60.00");
    private final String f203 = flight("203", ord, jfk, DAY.atTime(13, 30), minutes(120), regional(), "60.00");
    private final String f204 = flight("204", ord, jfk, DAY.atTime(18, 0), minutes(120), regional(), "50.00");
    private final String f205 = flight("205", ord, jfk, DAY.atTime(16, 0), minutes(120), regional(), "70.00");
    private final String f301 = catalog.addFlight(Flight.of("301", jfk, lhr, DAY.atTime(19, 0), minutes(420)), commuter(),
            ladder("400.00"), OverbookingPolicy.extraSeats(4)).id();
    private final String f302 = flight("302", jfk, lhr, NEXT_DAY.atTime(9, 0), minutes(420), regional(), "400.00");
    private final String f121 = flight("121", sfo, jfk, NEXT_DAY.atTime(8, 0), minutes(330), regional(), "180.00");
    private final String f122 = flight("122", sfo, jfk, NEXT_DAY.atTime(13, 0), minutes(330), regional(), "180.00");
    private final String f131 = flight("131", bos, jfk, NEXT_DAY.atTime(10, 0), minutes(75), regional(), "90.00");
    private final String f132 = flight("132", bos, jfk, NEXT_DAY.atTime(15, 0), minutes(75), commuter(), "90.00");
    private final String f701 = flight("701", lhr, jfk, LocalDate.of(2026, 12, 27).atTime(11, 0), minutes(480), regional(), "400.00");
    private final String f141 = flight("141", sfo, jfk, LocalDate.of(2026, 12, 28).atTime(8, 0), minutes(330), regional(), "180.00");

    public static void main(String[] args) {
        new AirlineReservationDemo().run();
    }

    private void run() {
        section(1, "Flights are instants; each airport shows them in its own time zone");
        for (String id : List.of(f301, f901)) {
            Flight flight = catalog.flight(id).flight();
            say("%s  %s %s -> %s %s  (%s in the air, %,.0f km)", flight.id(), flight.origin().code(),
                    LOCAL.format(flight.localDeparture()), flight.destination().code(), LOCAL.format(flight.localArrival()),
                    Itinerary.hours(flight.duration()), flight.distanceKm());
            say("    stored as %s -> %s", UTC.format(flight.departure()), UTC.format(flight.arrival()));
        }
        say("901 crosses the date line and lands at 04:45 on the day it left at 10:00: every rule compares instants.");

        section(2, "Nested fare classes: the cheapest close first, by sales and by advance purchase");
        say("Flight 111, %s, seats each class can still sell (16 economy seats; Q needs 14 days ahead, K 7):", sfo.city());
        for (String id : List.of(f111, f111Week, f111Soon)) {
            say("  %s  %s", id, open(id));
        }
        book(List.of(adult("Ann"), adult("Ben")), f111);
        book(List.of(adult("Cy"), adult("Di")), f111);
        BookingView eve = book(List.of(adult("Eve")), f111);
        say("Ann + Ben take 2 of the 3 Q seats. Cy + Di need 2 seats in one class: only 1 Q is left, so both pay K.");
        say("Eve, alone, still gets the last Q (class %s). Every sale also uses up the limits above it:", eve.segment(f111).fareClass());
        fares(f111);

        section(3, "Connections: minimum connection times, and the options nothing beats");
        List<Itinerary> options = reservations.search(new SearchRequest("SFO", "JFK", DAY, Cabin.ECONOMY, List.of(adult("Gil"))));
        options.forEach(option -> say("%s", option.describe()));
        say("Missing: 201 then 203, because 203 leaves ORD 30 minutes after 201 lands and ORD needs 50 to change planes.");
        say("Best options (no other option is at least as cheap, as fast and as direct, and better in one):");
        ConnectionSearch.bestOptions(options).forEach(option -> say("  %s", option.route()));

        section(4, "Booking is all or nothing across flights, and prices are checked again");
        book(group("Tour", 9), f202);
        book(group("Team", 6), f202);
        int winners = race(8, i -> book(List.of(adult("Racer " + i)), f201, f202));
        say("202 has 1 seat left; 8 people buy 201 + 202 at the same moment: %d succeeds.", winners);
        say("Seats sold on 201: %d. The losers hold nothing on 201, because a booking takes every flight or none.", sold(f201));
        Itinerary quote = options.getFirst();
        bookAndPay(List.of(adult("Dan"), adult("Eve")), f204);
        BookingView fay = bookAndPay(List.of(adult("Fay")), f204);
        BookingRequest gilsRequest = BookingRequest.of("gil-1", quote, List.of(adult("Gil")));
        try {
            reservations.book(gilsRequest);
        } catch (PriceChangedException e) {
            say("Gil was quoted %s for %s; Dan, Eve and Fay then took the last Q seats on 204.", quote.total(), quote.flightIds());
            say("Booking at the quote is refused: \"%s\"", e.getMessage());
            BookingView gil = remember(reservations.book(gilsRequest.accepting(e.newAmount())), "Gil");
            say("Gil accepts the new price: booking %s, %s, classes %s", gil.locator(), gil.total(),
                    gil.segments().stream().map(segment -> String.valueOf(segment.fareClass())).toList());
        }

        section(5, "Holds, payment and tickets: idempotent, and never expiring mid-payment");
        Itinerary nonstop = options.stream().filter(option -> option.stops() == 0).findFirst().orElseThrow();
        BookingRequest hanasRequest = BookingRequest.of("web-hana-1", nonstop, List.of(adult("Hana")));
        BookingView hana = remember(reservations.book(hanasRequest), "Hana");
        say("Hana holds %s on %s for %s, until %s.", hana.locator(), hana.flightIds(), hana.total(), UTC.format(hana.holdUntil()));
        say("Her browser retries the same request: booking %s again; 101 still counts %d sold.",
                reservations.book(hanasRequest).locator(), sold(f101));
        refused("The same request key for another trip", () -> reservations.book(new BookingRequest("web-hana-1",
                List.of(f201, f202), Cabin.ECONOMY, List.of(adult("Hana")), ANY_PRICE)));
        int chargesBefore = payments.charges();
        payments.declineNext(1);
        refused("Hana pays with a card that is declined", () -> reservations.pay(hana.locator()));
        BookingView ticketed = reservations.pay(hana.locator());
        String ticket = ticketed.tickets().get("P1");
        say("She pays again: %s, ticket %s (check digit valid: %s).", ticketed.status().label(), ticket, TicketNumbers.valid(ticket));
        say("Paying a third time returns the same ticket %s; her card was charged %s.",
                reservations.pay(hana.locator()).tickets().get("P1"), payments.charges() - chargesBefore == 1 ? "once" : (payments.charges() - chargesBefore) + " times");
        BookingView ivan = book(List.of(adult("Ivan")), f101);
        clock.advance(Duration.ofMinutes(21));
        reservations.expireHolds();
        say("Ivan holds %s but does not pay. 21 minutes later the sweeper runs: %s.", ivan.locator(),
                reservations.booking(ivan.locator()).status().label());
        say("  Message: \"%s\"", notifier.last(ivan.locator()));
        refused("Ivan tries to pay now", () -> reservations.pay(ivan.locator()));

        section(6, "Seats: cabin, exit row and lap rules, and one seat for one person");
        BookingView lena = bookAndPay(List.of(adult("Lena"), child("Theo"), infant("Ivy")), f101);
        refused("Theo, 8, picks exit-row seat 4A", () -> reservations.selectSeat(lena.locator(), f101, "P2", "4A"));
        refused("Lena, with Ivy on her lap, picks 4C", () -> reservations.selectSeat(lena.locator(), f101, "P1", "4C"));
        refused("Ivy picks 2A", () -> reservations.selectSeat(lena.locator(), f101, "P3", "2A"));
        refused("Lena picks business seat 1A", () -> reservations.selectSeat(lena.locator(), f101, "P1", "1A"));
        reservations.selectSeat(lena.locator(), f101, "P1", "2A");
        BookingView seated = reservations.selectSeat(lena.locator(), f101, "P2", "2B");
        say("Lena takes %s and Theo %s; Ivy flies on Lena's lap.", seated.seatOf(f101, "P1"), seated.seatOf(f101, "P2"));
        List<String> racers = IntStream.range(0, 6).mapToObj(i -> book(List.of(adult("Seat racer " + i)), f101).locator()).toList();
        int gotIt = race(racers.size(), i -> reservations.selectSeat(racers.get(i), f101, "P1", "3C"));
        String holder = racers.stream().filter(locator -> "3C".equals(reservations.booking(locator).seatOf(f101, "P1")))
                .map(names::get).findFirst().orElse("nobody");
        say("6 travellers click seat 3C at the same moment: %d gets it (%s).", gotIt, holder);

        section(7, "Waitlist: best status first, cleared all or nothing, ended when the class closes");
        BookingView omar = remember(reservations.joinWaitlist(waitlistRequest("Omar", Tier.NONE, f204), 'Q'), "Omar");
        clock.advance(Duration.ofMinutes(1));
        BookingView gwen = remember(reservations.joinWaitlist(waitlistRequest("Gwen", Tier.GOLD, f204), 'Q'), "Gwen");
        say("Class Q on 204 is full. Omar joins its waitlist at %s, then Gwen, a gold member.", omar.total());
        say("Waitlist order: %s", who(reservations.waitlist(f204)));
        BookingView fayCancelled = reservations.cancel(fay.locator());
        say("Fay cancels (refund %s, within 24 hours of booking). Gwen: \"%s\"", fayCancelled.refunded(), notifier.last(gwen.locator()));
        reservations.pay(gwen.locator());
        say("Gwen pays. Omar is still %s.", reservations.booking(omar.locator()).status().label());
        clock.set(Instant.parse("2026-12-08T00:00:00Z"));
        reservations.expireHolds();
        say("A week later Q stops selling for 204 (14 days ahead). The sweeper tells Omar: \"%s\"", notifier.last(omar.locator()));

        section(8, "Overbooking and the gate: no-shows, upgrades, volunteers, then denied boarding");
        OverbookingPolicy binomial = OverbookingPolicy.binomial(0.9, 0.05);
        for (int seats : List.of(16, 30, 180)) {
            int authorized = binomial.authorized(seats);
            say("%3d seats, 90%% show up: sell %d, so %.1f%% risk that more than %d come; selling %d would risk %.1f%%",
                    seats, authorized, 100 * OverbookingPolicy.oversaleRisk(authorized, seats, 0.9), seats, authorized + 1,
                    100 * OverbookingPolicy.oversaleRisk(authorized + 1, seats, 0.9));
        }
        say("Flight 301 (JFK to London) has 2 business and 8 economy seats, and sells 4 extra economy seats.");
        BookingView bea = bookAndPay(Cabin.BUSINESS, List.of(adult("Bea")), f301);
        BookingView zed = bookAndPay(List.of(adult("Zed")), f301, f701);
        reservations.selectSeat(zed.locator(), f301, "P1", "2C");
        List<String> economy = new ArrayList<>();
        economy.add(bookAndPay(List.of(member("Grace", Tier.GOLD)), f301).locator());
        for (String name : List.of("Ben", "Cleo", "Dara", "Ezra", "Finn", "Gus", "Hugo", "Iris", "Jude", "Kira")) {
            economy.add(bookAndPay(List.of(adult(name)), f301).locator());
        }
        BookingView lou = bookAndPay(List.of(member("Lou", Tier.SILVER), child("Max"), infant("Nia")), f302);
        at(jfk, DAY.atTime(17, 0));
        departures.checkIn(bea.locator(), f301);
        List<String> waiting = new ArrayList<>();
        for (String locator : economy) {
            waiting.addAll(departures.checkIn(locator, f301).waitingForSeats());
        }
        say("At 17:00, 11 economy passengers check in for the 7 seats Zed did not choose. Waiting at the gate: %s", waiting);
        CheckInResult family = departures.checkIn(lou.locator(), f302);
        say("Lou's family checks in for tomorrow's 302 and sits together: %s", family.boardingPasses().stream()
                .map(pass -> pass.name() + " " + pass.seat()).collect(Collectors.joining(", ")) + ", boarding group "
                + family.boardingPasses().getFirst().group());
        departures.volunteer(economy.get(1), f301);
        say("Ben volunteers to take a later flight.");
        at(jfk, DAY.atTime(18, 45));
        GateReport gate = departures.closeFlight(f301);
        say("18:45, the gate closes:");
        say("  no-show:   %s; seat 2C goes to the first waiting passenger, and the return %s is cancelled (%s)",
                who(gate.noShows()), f701, reservations.booking(zed.locator()).segment(f701).status());
        say("  upgraded:  %s, to business seat %s", who(gate.upgraded()),
                reservations.booking(economy.getFirst()).seatOf(f301, "P1"));
        BookingView ben = reservations.booking(economy.get(1));
        say("  volunteer: %s, now on %s, voucher %s", who(gate.volunteers()), ben.flightIds(), ben.compensation());
        BookingView kira = reservations.booking(economy.getLast());
        say("  denied:    %s, now on %s, compensation %s (%,.0f km, %s late)", who(gate.denied()), kira.flightIds(),
                kira.compensation(), catalog.flight(f301).flight().distanceKm(), Itinerary.hours(Duration.between(
                        catalog.flight(f301).flight().arrival(), catalog.flight(f302).flight().arrival())));
        say("  boarded %d people; vouchers and compensation total %s", gate.boarded(), gate.compensation());

        section(9, "A cancelled flight: the best customers get the scarce seats, the rest a full refund");
        book(group("Choir", 9), f122);
        book(group("Club", 5), f122);
        bookAndPay(List.of(adult("Olga"), child("Oscar")), f121);
        bookAndPay(List.of(member("Pia", Tier.PLATINUM)), f121);
        bookAndPay(Cabin.BUSINESS, List.of(adult("Rex"), adult("Sam")), f121);
        BookingView uma = bookAndPay(List.of(adult("Uma")), f121);
        say("Tomorrow's 122 has 2 economy and 2 business seats left when 121 is cancelled for snow.");
        DisruptionReport cancelled = disruptions.cancelFlight(f121, "a snowstorm");
        say("Rebooked on 122 (status first, then business, then who booked first): %s", who(cancelled.rebooked()));
        say("Refunded: %s. Their message: \"%s\"", who(cancelled.refunded()), notifier.last(cancelled.refunded().getFirst()));
        say("Uma booked after the Ortiz family but fits the last seat; a party is never split. Uma: \"%s\"",
                notifier.last(uma.locator()));

        section(10, "Aircraft swaps: lost seats are taken back; new seats clear the waitlist");
        BookingView vic = bookAndPay(List.of(adult("Vic")), f131);
        reservations.selectSeat(vic.locator(), f131, "P1", "5A");
        BookingView wes = bookAndPay(List.of(adult("Wes")), f131);
        reservations.selectSeat(wes.locator(), f131, "P1", "4B");
        departures.checkIn(wes.locator(), f131);
        BookingView xia = bookAndPay(List.of(adult("Xia")), f131);
        reservations.selectSeat(xia.locator(), f131, "P1", "2A");
        List<String> affected = disruptions.changeAircraft(f131, commuter());
        say("131 swaps its 18-seat aircraft for a 10-seat one. Affected: %s", who(affected));
        say("  Vic (5A, not checked in): \"%s\"", notifier.last(vic.locator()));
        say("  Wes (4B, checked in):     \"%s\"", notifier.last(wes.locator()));
        say("  Xia keeps %s.", reservations.booking(xia.locator()).seatOf(f131, "P1"));
        book(group("Crew", 8), f132);
        BookingView yara = remember(reservations.joinWaitlist(waitlistRequest("Yara", Tier.NONE, f132), 'Y'), "Yara");
        disruptions.changeAircraft(f132, regional());
        say("132 is full and Yara waits for class Y; it gets the bigger aircraft. Yara is now %s: \"%s\"",
                reservations.booking(yara.locator()).status().label(), notifier.last(yara.locator()));

        section(11, "Refunds follow the fare, and the books balance");
        BookingView nora = bookAndPay(List.of(adult("Nora")), f141);
        BookingView otto = bookAndPay(List.of(adult("Otto")), f141);
        BookingView quinn = bookAndPay(Cabin.BUSINESS, List.of(adult("Quinn"), adult("Rae")), f141);
        clock.advance(Duration.ofHours(2));
        say("Nora cancels 2 hours after paying %s for a trip 8 days away: refund %s (24-hour rule).", nora.paid(),
                reservations.cancel(nora.locator()).refunded());
        clock.advance(Duration.ofDays(2));
        say("Otto cancels 2 days after paying %s for class %s: refund %s, the taxes only.", otto.paid(),
                otto.segment(f141).fareClass(), reservations.cancel(otto.locator()).refunded());
        say("Quinn cancels 2 days after paying %s for refundable class %s: refund %s; cancelling again refunds %s in total.",
                quinn.paid(), quinn.segment(f141).fareClass(), reservations.cancel(quinn.locator()).refunded(),
                reservations.cancel(quinn.locator()).refunded());
        say("Cards charged %s in all; refunds %s.", payments.charged(), payments.refunded());
        List<String> problems = reservations.check();
        say("Consistency check of every flight, seat map, waitlist and booking: %s",
                problems.isEmpty() ? "no problems" : problems);
    }

    // ---- Set-up ---------------------------------------------------------------------------------------------------

    private Airport airport(String code, String city, String zone, int connectMinutes, double latitude, double longitude) {
        return catalog.addAirport(new Airport(code, city, ZoneId.of(zone), minutes(connectMinutes), latitude, longitude));
    }

    private String flight(String number, Airport from, Airport to, LocalDateTime departure, Duration duration,
                          AircraftType aircraft, String economyFare) {
        return catalog.addFlight(Flight.of(number, from, to, departure, duration), aircraft, ladder(economyFare),
                OverbookingPolicy.none()).id();
    }

    /** The standard ladder, business at four times the economy fare. */
    private static FareLadder ladder(String economyFare) {
        Money economy = Money.of(economyFare);
        return FareLadder.standard(economy, economy.times(4));
    }

    /** 2 business seats in row 1, 16 economy seats in rows 2-5 with an exit row 4, room for 2 lap infants. */
    private static AircraftType regional() {
        return AircraftType.builder("Regional 18").cabin(Cabin.BUSINESS, 1, 1, "AB").cabin(Cabin.ECONOMY, 2, 5, "AB|CD")
                .exitRows(4).infantLimit(2).build();
    }

    /** 2 business seats in row 1 and 8 economy seats in rows 2-3. */
    private static AircraftType commuter() {
        return AircraftType.builder("Commuter 10").cabin(Cabin.BUSINESS, 1, 1, "AB").cabin(Cabin.ECONOMY, 2, 3, "AB|CD")
                .build();
    }

    private static Traveler adult(String name) {
        return new Traveler(name, LocalDate.of(1988, 3, 14), Tier.NONE);
    }

    private static Traveler member(String name, Tier tier) {
        return new Traveler(name, LocalDate.of(1979, 9, 2), tier);
    }

    private static Traveler child(String name) {
        return new Traveler(name, LocalDate.of(2018, 4, 9), Tier.NONE);
    }

    private static Traveler infant(String name) {
        return new Traveler(name, LocalDate.of(2026, 2, 11), Tier.NONE);
    }

    private static List<Traveler> group(String name, int size) {
        return IntStream.rangeClosed(1, size).mapToObj(i -> adult(name + " " + i)).toList();
    }

    private static Duration minutes(int minutes) {
        return Duration.ofMinutes(minutes);
    }

    // ---- Helpers --------------------------------------------------------------------------------------------------

    private BookingView book(Cabin cabin, List<Traveler> travellers, String... flightIds) {
        BookingView booking = reservations.book(new BookingRequest("demo-" + keys.incrementAndGet(), List.of(flightIds),
                cabin, travellers, ANY_PRICE));
        String name = travellers.size() > 3 ? travellers.getFirst().name().replaceAll(" \\d+$", "") + " group"
                : travellers.stream().map(Traveler::name).collect(Collectors.joining(" + "));
        return remember(booking, travellers.getFirst().name().equals("Olga") ? "the Ortiz family" : name);
    }

    private BookingView book(List<Traveler> travellers, String... flightIds) {
        return book(Cabin.ECONOMY, travellers, flightIds);
    }

    private BookingView bookAndPay(Cabin cabin, List<Traveler> travellers, String... flightIds) {
        return reservations.pay(book(cabin, travellers, flightIds).locator());
    }

    private BookingView bookAndPay(List<Traveler> travellers, String... flightIds) {
        return bookAndPay(Cabin.ECONOMY, travellers, flightIds);
    }

    private BookingView remember(BookingView booking, String name) {
        names.put(booking.locator(), name);
        return booking;
    }

    private BookingRequest waitlistRequest(String name, Tier tier, String flightId) {
        return new BookingRequest("wait-" + name, List.of(flightId), Cabin.ECONOMY, List.of(member(name, tier)), ANY_PRICE);
    }

    private String who(List<String> locators) {
        return locators.isEmpty() ? "nobody" : locators.stream().map(names::get).collect(Collectors.joining(", "));
    }

    private int sold(String flightId) {
        return reservations.availability(flightId, Cabin.ECONOMY).stream().mapToInt(BucketAvailability::sold).sum();
    }

    private String open(String flightId) {
        return reservations.availability(flightId, Cabin.ECONOMY).stream()
                .map(bucket -> bucket.code() + " " + bucket.available()).collect(Collectors.joining(" | "));
    }

    private void fares(String flightId) {
        say("  class   price  limit  sold  can sell");
        for (BucketAvailability bucket : reservations.availability(flightId, Cabin.ECONOMY)) {
            say("    %s  %7s  %5d  %4d  %8d", bucket.code(), bucket.price(), bucket.limit(), bucket.sold(), bucket.available());
        }
    }

    private void at(Airport airport, LocalDateTime local) {
        clock.set(local.atZone(airport.zone()).toInstant());
    }

    /** Runs the task on many threads released at once; returns how many were not refused. */
    private static int race(int threads, IntConsumer task) {
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<Boolean>> results = new ArrayList<>();
        for (int i = 0; i < threads; i++) {
            int index = i;
            results.add(pool.submit(() -> {
                start.await();
                try {
                    task.accept(index);
                    return true;
                } catch (ReservationException refused) {
                    return false;
                }
            }));
        }
        start.countDown();
        int succeeded = 0;
        try {
            for (Future<Boolean> result : results) {
                succeeded += result.get() ? 1 : 0;
            }
        } catch (InterruptedException | ExecutionException e) {
            throw new IllegalStateException(e);
        } finally {
            pool.shutdown();
        }
        return succeeded;
    }

    private static void section(int number, String title) {
        System.out.printf("%n== %d. %s ==%n", number, title);
    }

    private static void say(String format, Object... args) {
        System.out.println("  " + String.format(Locale.ENGLISH, format, args));
    }

    private static void refused(String what, Runnable action) {
        try {
            action.run();
            say("%s: allowed", what);
        } catch (ReservationException e) {
            say("%s: refused, \"%s\"", what, e.getMessage());
        }
    }

    /** A payment provider that approves unless told to decline, and answers a repeated key with its first answer. */
    private static final class DemoPayments implements PaymentGateway {

        private final Map<String, PaymentResult> answers = new ConcurrentHashMap<>();
        private final Set<String> refundKeys = ConcurrentHashMap.newKeySet();
        private final AtomicInteger declines = new AtomicInteger();
        private final AtomicInteger approved = new AtomicInteger();
        private final AtomicLong charged = new AtomicLong();
        private final AtomicLong refunded = new AtomicLong();

        @Override
        public PaymentResult charge(String key, Money amount) {
            return answers.computeIfAbsent(key, k -> {
                if (declines.getAndUpdate(n -> Math.max(0, n - 1)) > 0) {
                    return PaymentResult.declined();
                }
                charged.addAndGet(amount.cents());
                return PaymentResult.approved("PAY-" + approved.incrementAndGet());
            });
        }

        @Override
        public void refund(String key, Money amount) {
            if (refundKeys.add(key)) {
                refunded.addAndGet(amount.cents());
            }
        }

        private void declineNext(int count) {
            declines.set(count);
        }

        private int charges() {
            return approved.get();
        }

        private Money charged() {
            return new Money(charged.get());
        }

        private Money refunded() {
            return new Money(refunded.get());
        }
    }

    /** Keeps each booking's messages; production would write them to an outbox. */
    private static final class DemoNotifier implements Notifier {

        private final Map<String, List<String>> messages = new ConcurrentHashMap<>();

        @Override
        public void send(String locator, String message) {
            messages.computeIfAbsent(locator, key -> new CopyOnWriteArrayList<>()).add(message);
        }

        private String last(String locator) {
            List<String> all = messages.getOrDefault(locator, List.of());
            return all.isEmpty() ? "(none)" : all.getLast();
        }
    }

    /** A clock the demo moves forward by hand, to show what happens minutes or days later. */
    private static final class DemoClock extends Clock {

        private volatile Instant now;

        private DemoClock(Instant start) {
            this.now = start;
        }

        private void advance(Duration duration) {
            now = now.plus(duration);
        }

        private void set(Instant instant) {
            now = instant;
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }
}
