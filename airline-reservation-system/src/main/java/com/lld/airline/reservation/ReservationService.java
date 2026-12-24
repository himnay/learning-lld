package com.lld.airline.reservation;

import com.lld.airline.PriceChangedException;
import com.lld.airline.ReservationException;
import com.lld.airline.flight.BucketAvailability;
import com.lld.airline.flight.CabinInventory;
import com.lld.airline.flight.FareBucket;
import com.lld.airline.flight.Flight;
import com.lld.airline.flight.FlightCatalog;
import com.lld.airline.flight.FlightInventory;
import com.lld.airline.flight.FlightStatus;
import com.lld.airline.flight.SeatAllocator;
import com.lld.airline.model.Cabin;
import com.lld.airline.model.Money;
import com.lld.airline.model.Passenger;
import com.lld.airline.model.PassengerType;
import com.lld.airline.network.Airport;
import com.lld.airline.network.Seat;
import com.lld.airline.search.ConnectionSearch;
import com.lld.airline.search.Itinerary;
import com.lld.airline.search.PricedLeg;
import com.lld.airline.search.SearchRequest;
import com.lld.airline.search.SeatRule;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.random.RandomGenerator;
import java.util.stream.Collectors;

/**
 * Bookings from search to ticket: all-or-nothing holds across connecting flights, payment, cancellation and refunds,
 * seats, and waitlists. {@link DepartureControl} and {@link DisruptionService} work on the same bookings through the
 * package-private methods at the end.
 *
 * <p>Locking: every booking and every flight has its own lock. A thread takes booking locks before flight locks, each
 * group in one fixed order (locator, then flight id), and never asks for a booking lock while it holds a flight lock.
 * So no two operations can wait on each other in a cycle, and a booking that touches three flights changes all three
 * or none. Payment calls and waitlist clearing run with no lock held.
 */
public final class ReservationService {

    static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm 'UTC'").withZone(ZoneOffset.UTC);
    private static final int MAX_FLIGHTS = 8;
    private static final Set<BookingStatus> HOLDING =
            EnumSet.of(BookingStatus.HELD, BookingStatus.PAYMENT_PENDING, BookingStatus.TICKETED);

    /** Highest status first, then whoever asked first. */
    private static final Comparator<Booking> WAITLIST_ORDER = Comparator
            .comparing(Booking::bestTier, Comparator.reverseOrder())
            .thenComparing((Booking booking) -> booking.waitlistedAt)
            .thenComparingLong(booking -> booking.sequence);

    /** The outcome of moving a booking off a disrupted flight. */
    record RebookOutcome(boolean affected, Itinerary itinerary) {

        boolean rebooked() {
            return itinerary != null;
        }
    }

    private record Attempt(String fingerprint, CompletableFuture<String> locator) {
    }

    private record PaymentStart(String key, Money amount, List<FlightInventory> released) {
    }

    private record Released(BookingView view, Money refund, List<FlightInventory> flights) {
    }

    /**
     * What to replace: segments {@code from} to {@code to} of the trip. {@code kept} are the flights among them that
     * still go; the booking already has its seats there, so the new route may use them however full they are.
     */
    private record RebookPlan(List<Segment> segments, int from, int to, Airport origin, Airport destination,
                              Instant earliest, Instant arriveBy, Cabin cabin, Map<FlightInventory, Segment> kept) {
    }

    private final FlightCatalog catalog;
    private final AirlineSettings settings;
    private final Clock clock;
    private final PaymentGateway payments;
    private final Notifier notifier;
    private final ConnectionSearch search;
    private final RecordLocators locators;
    private final TicketNumbers tickets = new TicketNumbers("999");
    private final Map<String, Booking> bookings = new ConcurrentHashMap<>();
    private final Set<String> usedLocators = ConcurrentHashMap.newKeySet();
    private final Map<String, Attempt> attempts = new ConcurrentHashMap<>();
    private final Map<String, Set<String>> waitlists = new ConcurrentHashMap<>();
    /** Refunds the provider has not confirmed yet, by key; the sweeper sends them again. */
    private final Map<String, Money> owedRefunds = new ConcurrentHashMap<>();
    private final AtomicLong sequence = new AtomicLong();

    public ReservationService(FlightCatalog catalog, AirlineSettings settings, Clock clock, PaymentGateway payments,
                              Notifier notifier, RandomGenerator random) {
        this.catalog = catalog;
        this.settings = settings;
        this.clock = clock;
        this.payments = payments;
        this.notifier = notifier;
        this.search = new ConnectionSearch(catalog, settings.pricing(), settings.limits(), clock);
        this.locators = new RecordLocators(random);
    }

    // ---- Searching -------------------------------------------------------------------------------------------------

    /** Trips on sale for the whole party, cheapest first. */
    public List<Itinerary> search(SearchRequest request) {
        return search.search(request.origin(), request.destination(), request.date(), request.cabin(),
                Passenger.from(request.travellers()), SeatRule.sale(settings.salesCutoff()));
    }

    // ---- Booking ---------------------------------------------------------------------------------------------------

    /**
     * Holds seats on every flight of the trip, or on none: the flights are locked together, each is checked, and only
     * then are they all sold. Refused with {@link PriceChangedException} if the trip now costs more than the traveller
     * accepted; a lower price is simply honoured. A retry with the same key returns the same booking.
     */
    public BookingView book(BookingRequest request) {
        return once(request.key(), "book " + request.fingerprint(), () -> hold(request));
    }

    /**
     * Puts the trip on the waitlist for one fare class, at today's price for that class, when some flight cannot sell
     * it now. It clears by itself, best status first, once every flight has room in that class.
     */
    public BookingView joinWaitlist(BookingRequest request, char fareClass) {
        return once(request.key(), "waitlist " + fareClass + " " + request.fingerprint(), () -> queue(request, fareClass));
    }

    /**
     * Pays for a held booking and issues tickets. The booking is marked as paying first, so its hold cannot expire
     * while the payment provider answers, and no lock is held during that call. Paying a ticketed booking again does
     * nothing.
     */
    public BookingView pay(String locator) {
        Booking booking = lookup(locator);
        PaymentStart start = lockedBooking(booking, () -> {
            switch (booking.status) {
                case TICKETED -> {
                    return null;
                }
                case HELD -> { }
                case PAYMENT_PENDING -> {
                    if (!booking.paymentInDoubt) {
                        throw new ReservationException("A payment for booking " + locator + " is already in progress");
                    }
                    booking.paymentInDoubt = false;
                    return new PaymentStart(booking.paymentKey, booking.paymentAmount, List.of());
                }
                default -> throw new ReservationException("Booking " + locator + " is " + booking.status.label() + " and cannot be paid");
            }
            if (clock.instant().isAfter(booking.holdUntil)) {
                return new PaymentStart(null, null, expire(booking));
            }
            booking.status = BookingStatus.PAYMENT_PENDING;
            booking.paymentAttempts++;
            booking.paymentKey = "pay-" + locator + "-" + booking.paymentAttempts;
            booking.paymentAmount = booking.total.minus(booking.paid);
            return new PaymentStart(booking.paymentKey, booking.paymentAmount, List.of());
        });
        if (start == null) {
            return booking(locator);
        }
        if (start.key() == null) {
            clearWaitlists(start.released());
            throw new ReservationException("The hold on booking " + locator + " has expired; please book again");
        }
        return settle(booking, start);
    }

    /**
     * Calls the provider with no lock held, then applies its answer. If the provider does not answer, the outcome is
     * unknown: the booking keeps its seats, and the same key is retried later (by the traveller or the sweeper), so
     * the provider either returns its first answer or charges now, never twice. An approval that comes after check-in
     * has closed is too late to fly: the booking expires and the charge is refunded.
     */
    private BookingView settle(Booking booking, PaymentStart start) {
        String locator = booking.locator;
        PaymentResult result;
        try {
            result = payments.charge(start.key(), start.amount());
        } catch (RuntimeException noAnswer) {
            read(booking, () -> {
                booking.paymentInDoubt = true;
                booking.note("The payment provider did not answer payment " + start.key());
                return null;
            });
            throw new ReservationException("The payment provider did not answer; booking " + locator
                    + " keeps its seats while the same payment is retried, so it cannot be charged twice");
        }
        List<FlightInventory> freed = new ArrayList<>();
        BookingView view = lockedBooking(booking, () -> {
            FlightInventory first = booking.segments.getFirst().flight;
            if (booking.status == BookingStatus.PAYMENT_PENDING && result.approved()
                    && first.status() != FlightStatus.CANCELLED && !changesOpen(first)) {
                freed.addAll(expire(booking));
            }
            if (booking.status != BookingStatus.PAYMENT_PENDING) {
                if (result.approved()) {
                    booking.paid = booking.paid.plus(start.amount());
                    booking.refunded = booking.refunded.plus(start.amount());
                }
                return null;
            }
            if (result.approved()) {
                booking.paid = booking.paid.plus(start.amount());
                booking.status = BookingStatus.TICKETED;
                booking.holdUntil = null;
                booking.paymentReference = result.reference();
                for (Passenger passenger : booking.passengers) {
                    booking.tickets.put(passenger.id(), tickets.next());
                }
                tell(booking, "Booking " + locator + " is ticketed: " + String.join(", ", booking.tickets.values()));
            } else {
                booking.status = BookingStatus.HELD;
                booking.note("A payment of " + start.amount() + " was declined");
            }
            return view(booking);
        });
        if (view == null) {
            if (result.approved()) {
                refund("refund-" + start.key(), start.amount());
            }
            clearWaitlists(freed);
            throw new ReservationException("Booking " + locator + " was cancelled while the payment ran; any charge was refunded");
        }
        if (!result.approved()) {
            throw new ReservationException("The payment was declined; booking " + locator + " stays held until "
                    + TIME.format(view.holdUntil()));
        }
        return view;
    }

    /** Asks the provider again, with the same key, about a payment it did not answer. */
    private void retryPayment(Booking booking) {
        PaymentStart start = read(booking, () -> {
            if (!booking.paymentInDoubt) {
                return null;
            }
            booking.paymentInDoubt = false;
            return new PaymentStart(booking.paymentKey, booking.paymentAmount, List.of());
        });
        if (start != null) {
            try {
                settle(booking, start);
            } catch (ReservationException stillUnknownOrSettled) {
                // still no answer (retried next sweep), or declined, or refunded: the booking records which
            }
        }
    }

    /** Owes the refund first and sends it second, so a provider that does not answer cannot make it disappear. */
    private void refund(String key, Money amount) {
        if (amount.isPositive()) {
            owedRefunds.put(key, amount);
            sendRefund(key, amount);
        }
    }

    private void sendRefund(String key, Money amount) {
        try {
            payments.refund(key, amount);
            owedRefunds.remove(key);
        } catch (RuntimeException noAnswer) {
            // still owed: the next sweep sends it again with the same key
        }
    }

    /**
     * Cancels a booking and frees its seats. A ticketed booking gets back the fare and taxes of every unflown flight
     * if its fare is refundable, the airline has cancelled a flight of the trip, or it is cancelled within 24 hours of booking a
     * trip at least 7 days away; otherwise only the taxes. Cancelling again changes nothing; a flown trip cannot be
     * cancelled.
     */
    public BookingView cancel(String locator) {
        Booking booking = lookup(locator);
        Released outcome = lockedBooking(booking, () -> switch (booking.status) {
            case CANCELLED, EXPIRED -> new Released(view(booking), Money.ZERO, List.of());
            case PAYMENT_PENDING -> throw new ReservationException("A payment for booking " + locator + " is in progress; try again in a moment");
            case WAITLISTED -> {
                leaveWaitlist(booking);
                booking.status = BookingStatus.CANCELLED;
                tell(booking, "Booking " + locator + " has left the waitlist");
                yield new Released(view(booking), Money.ZERO, List.of());
            }
            case HELD, TICKETED -> cancelHeldOrTicketed(booking);
        });
        refund("refund-" + locator, outcome.refund());
        clearWaitlists(outcome.flights());
        return outcome.view();
    }

    /** Chooses a seat for one passenger on one flight, giving up any seat they had there. */
    public BookingView selectSeat(String locator, String flightId, String passengerId, String seatCode) {
        Booking booking = lookup(locator);
        return lockedBooking(booking, () -> {
            if (!HOLDING.contains(booking.status)) {
                throw new ReservationException("Seats can be chosen only on a held or ticketed booking");
            }
            Segment segment = booking.activeSegment(flightId)
                    .orElseThrow(() -> new ReservationException("Flight " + flightId + " is not in booking " + locator));
            FlightInventory flight = segment.flight;
            String number = flight.flight().number();
            if (segment.status == CouponStatus.CHECKED_IN) {
                throw new ReservationException("Seats on flight " + number + " cannot be changed after check-in");
            }
            if (!changesOpen(flight)) {
                throw new ReservationException("Seat selection for flight " + number + " has closed");
            }
            Passenger passenger = booking.passenger(passengerId);
            if (!passenger.typeOn(flight.flight().date()).needsSeat()) {
                throw new ReservationException(passenger.name() + " travels on a lap and has no seat");
            }
            Seat seat = flight.aircraft().seat(seatCode)
                    .orElseThrow(() -> new ReservationException("Seat " + seatCode + " does not exist on flight " + number));
            if (seat.cabin() != segment.cabin) {
                throw new ReservationException("Seat " + seatCode + " is not in " + segment.cabin.label());
            }
            String holder = holder(booking, passengerId);
            Optional<String> current = flight.seatHolder(seatCode);
            if (current.isPresent()) {
                if (current.get().equals(holder)) {
                    return view(booking);
                }
                throw new ReservationException("Seat " + seatCode + " on flight " + number + " is taken");
            }
            if (seat.exitRow() && !exitAllowed(booking, segment, passenger)) {
                throw new ReservationException("Exit row seats are for adults of 15 or older without a lap infant");
            }
            String previous = segment.seats.put(passengerId, seatCode);
            if (previous != null) {
                flight.freeSeat(previous, holder);
            }
            flight.assignSeat(seatCode, holder);
            booking.note(passenger.name() + " chose seat " + seatCode + " on flight " + number);
            return view(booking);
        });
    }

    /**
     * The sweeper, run every minute or so. Expires holds whose time ran out, releasing their seats to the waitlists;
     * ends waitlist requests that can never clear because a flight's sales or the requested class stopped selling
     * (advance purchase); and asks the provider again about payments and refunds it did not answer. Returns how many
     * holds expired.
     */
    public int expireHolds() {
        Instant now = clock.instant();
        int expired = 0;
        Set<FlightInventory> released = new LinkedHashSet<>();
        for (Booking booking : List.copyOf(bookings.values())) {
            if (booking.status == BookingStatus.WAITLISTED) {
                lockedBooking(booking, () -> endIfUnsellable(booking, now));
                continue;
            }
            if (booking.status != BookingStatus.HELD) {
                continue;
            }
            List<FlightInventory> freed = lockedBooking(booking, () ->
                    booking.status == BookingStatus.HELD && now.isAfter(booking.holdUntil) ? expire(booking) : null);
            if (freed != null) {
                expired++;
                released.addAll(freed);
            }
        }
        clearWaitlists(released);
        for (Booking booking : List.copyOf(bookings.values())) {
            if (booking.paymentInDoubt) {
                retryPayment(booking);
            }
        }
        Map.copyOf(owedRefunds).forEach(this::sendRefund);
        return expired;
    }

    // ---- Reading ---------------------------------------------------------------------------------------------------

    public BookingView booking(String locator) {
        Booking booking = lookup(locator);
        return read(booking, () -> view(booking));
    }

    /** Every fare class of a cabin: price, seats sold, booking limit, and seats it can still sell. */
    public List<BucketAvailability> availability(String flightId, Cabin cabin) {
        FlightInventory flight = catalog.flight(flightId);
        return locked(List.of(), List.of(flight), () -> {
            CabinInventory inventory = flight.cabin(cabin);
            Instant now = clock.instant();
            List<BucketAvailability> classes = new ArrayList<>();
            for (int i = 0; i < inventory.buckets().size(); i++) {
                FareBucket bucket = inventory.buckets().get(i);
                classes.add(new BucketAvailability(bucket.code(), bucket.price(), inventory.sold(i), inventory.limit(i),
                        inventory.available(i, now, flight.flight().departure())));
            }
            return classes;
        });
    }

    public Set<String> takenSeats(String flightId) {
        FlightInventory flight = catalog.flight(flightId);
        return locked(List.of(), List.of(flight), () -> Collections.unmodifiableSet(new TreeSet<>(flight.seatHolders().keySet())));
    }

    /** Waitlisted bookings for a flight in the order they would clear. */
    public List<String> waitlist(String flightId) {
        return waitlists.getOrDefault(flightId, Set.of()).stream()
                .map(bookings::get)
                .filter(Objects::nonNull)
                .filter(booking -> booking.status == BookingStatus.WAITLISTED)
                .sorted(WAITLIST_ORDER)
                .map(booking -> booking.locator)
                .toList();
    }

    /**
     * Checks that the flights and the bookings tell the same story: seats sold per class, lap infants, the seat map and
     * the passenger list of every flight against the bookings holding them, plus tickets, holds and waitlists. Returns
     * the problems found; empty means consistent. Locks everything, so run it when traffic is quiet.
     */
    public List<String> check() {
        List<Booking> all = List.copyOf(bookings.values());
        List<FlightInventory> flights = catalog.flights();
        return locked(all, flights, () -> {
            List<String> problems = new ArrayList<>();
            Map<FlightInventory, Map<Cabin, int[]>> sold = new HashMap<>();
            Map<FlightInventory, Integer> infants = new HashMap<>();
            Map<FlightInventory, Map<String, String>> seats = new HashMap<>();
            Map<FlightInventory, Set<String>> manifests = new HashMap<>();
            for (Booking booking : all) {
                String name = "Booking " + booking.locator;
                for (Segment segment : booking.segments) {
                    FlightInventory flight = segment.flight;
                    if (!segment.active) {
                        if (!segment.seats.isEmpty()) {
                            problems.add(name + " keeps seats on " + flight.id() + " without holding the flight");
                        }
                        continue;
                    }
                    sold.computeIfAbsent(flight, f -> new EnumMap<>(Cabin.class))
                            .computeIfAbsent(segment.cabin, c -> new int[flight.cabin(c).buckets().size()])[segment.bucket] += segment.seated;
                    infants.merge(flight, segment.infants, Integer::sum);
                    manifests.computeIfAbsent(flight, f -> new HashSet<>()).add(booking.locator);
                    for (Map.Entry<String, String> seat : segment.seats.entrySet()) {
                        if (seats.computeIfAbsent(flight, f -> new HashMap<>()).put(seat.getValue(), holder(booking, seat.getKey())) != null) {
                            problems.add("Seat " + seat.getValue() + " on " + flight.id() + " is given twice");
                        }
                        Optional<Seat> real = flight.aircraft().seat(seat.getValue());
                        if (real.isEmpty() || real.get().cabin() != segment.cabin) {
                            problems.add(name + " sits in " + seat.getValue() + ", outside its cabin on " + flight.id());
                        }
                    }
                }
                boolean holds = booking.segments.stream().anyMatch(segment -> segment.active);
                switch (booking.status) {
                    case TICKETED -> {
                        if (booking.tickets.size() != booking.passengers.size()) {
                            problems.add(name + " is ticketed without a ticket for everyone");
                        }
                        if (!booking.paid.equals(booking.total)) {
                            problems.add(name + " is ticketed but paid " + booking.paid + " of " + booking.total);
                        }
                    }
                    case HELD, PAYMENT_PENDING -> {
                        if (booking.holdUntil == null || !holds) {
                            problems.add(name + " is " + booking.status.label() + " but holds no seats");
                        }
                    }
                    case WAITLISTED -> {
                        if (holds) {
                            problems.add(name + " is waitlisted but holds seats");
                        }
                        for (FlightInventory flight : booking.flights()) {
                            if (!waitlists.getOrDefault(flight.id(), Set.of()).contains(booking.locator)) {
                                problems.add(name + " is missing from the waitlist of " + flight.id());
                            }
                        }
                    }
                    case CANCELLED, EXPIRED -> {
                        if (booking.segments.stream().anyMatch(s -> s.active && s.flight.status() == FlightStatus.SCHEDULED)) {
                            problems.add(name + " is " + booking.status.label() + " but still holds seats");
                        }
                    }
                }
            }
            for (FlightInventory flight : flights) {
                for (Cabin cabin : Cabin.values()) {
                    CabinInventory inventory = flight.cabin(cabin);
                    int[] expected = sold.getOrDefault(flight, Map.of()).getOrDefault(cabin, new int[inventory.buckets().size()]);
                    for (int i = 0; i < expected.length; i++) {
                        if (inventory.sold(i) != expected[i]) {
                            problems.add(flight.id() + " class " + inventory.buckets().get(i).code() + " counts "
                                    + inventory.sold(i) + " sold, but bookings hold " + expected[i]);
                        }
                    }
                }
                if (flight.infants() != infants.getOrDefault(flight, 0)) {
                    problems.add(flight.id() + " counts " + flight.infants() + " infants, but bookings hold " + infants.getOrDefault(flight, 0));
                }
                if (!flight.seatHolders().equals(seats.getOrDefault(flight, Map.of()))) {
                    problems.add("The seat map of " + flight.id() + " does not match its bookings");
                }
                if (!flight.bookings().equals(manifests.getOrDefault(flight, Set.of()))) {
                    problems.add("The passenger list of " + flight.id() + " does not match its bookings");
                }
            }
            waitlists.forEach((flightId, locators) -> locators.forEach(locator -> {
                Booking booking = bookings.get(locator);
                if (booking == null || booking.status != BookingStatus.WAITLISTED) {
                    problems.add(locator + " is on the waitlist of " + flightId + " without waiting");
                }
            }));
            return problems;
        });
    }

    // ---- Booking internals -----------------------------------------------------------------------------------------

    /** Runs a booking request once per key; concurrent and later duplicates get the first result. Failures are not kept. */
    private BookingView once(String key, String fingerprint, Supplier<Booking> action) {
        if (key == null || key.isBlank()) {
            throw new ReservationException("Every booking request needs an idempotency key");
        }
        Attempt mine = new Attempt(fingerprint, new CompletableFuture<>());
        Attempt first = attempts.putIfAbsent(key, mine);
        if (first != null) {
            if (!first.fingerprint().equals(fingerprint)) {
                throw new ReservationException("Request key " + key + " was already used for a different request");
            }
            try {
                return booking(first.locator().join());
            } catch (CompletionException e) {
                throw e.getCause() instanceof RuntimeException cause ? cause : e;
            }
        }
        try {
            Booking booking = action.get();
            mine.locator().complete(booking.locator);
            return read(booking, () -> view(booking));
        } catch (RuntimeException e) {
            attempts.remove(key, mine);
            mine.locator().completeExceptionally(e);
            throw e;
        }
    }

    private Booking hold(BookingRequest request) {
        List<FlightInventory> flights = flights(request.flightIds());
        List<Passenger> party = Passenger.from(request.travellers());
        checkTrip(flights, party);
        Booking booking = newBooking(party);
        return locked(List.of(booking), flights, () -> {
            Instant now = clock.instant();
            SeatRule rule = SeatRule.sale(settings.salesCutoff());
            List<PricedLeg> legs = new ArrayList<>();
            for (FlightInventory flight : flights) {
                legs.add(search.offer(flight, request.cabin(), party, rule)
                        .orElseThrow(() -> new ReservationException(whyNot(flight, request.cabin(), party, now))));
            }
            Itinerary itinerary = search.itinerary(legs, party);
            if (itinerary.total().compareTo(request.acceptedTotal()) > 0) {
                throw new PriceChangedException(itinerary.total());
            }
            for (int i = 0; i < flights.size(); i++) {
                Segment segment = Segment.priced(flights.get(i), legs.get(i), party, settings.pricing());
                booking.segments.add(segment);
                sell(booking, segment);
            }
            booking.total = itinerary.total();
            booking.status = BookingStatus.HELD;
            booking.holdUntil = earlier(now.plus(settings.holdTime()), booking.firstDeparture().minus(settings.salesCutoff()));
            bookings.put(booking.locator, booking);
            tell(booking, "Booking " + booking.locator + " holds " + String.join(" + ", itinerary.flightIds())
                    + " until " + TIME.format(booking.holdUntil) + ": pay " + booking.total + " to keep it");
            return booking;
        });
    }

    private Booking queue(BookingRequest request, char fareClass) {
        List<FlightInventory> flights = flights(request.flightIds());
        List<Passenger> party = Passenger.from(request.travellers());
        checkTrip(flights, party);
        Booking booking = newBooking(party);
        return locked(List.of(booking), flights, () -> {
            Instant now = clock.instant();
            SeatRule rule = SeatRule.fareClass(fareClass, settings.salesCutoff());
            boolean roomEverywhere = true;
            List<PricedLeg> legs = new ArrayList<>();
            for (FlightInventory flight : flights) {
                CabinInventory inventory = flight.cabin(request.cabin());
                int index = inventory.indexOf(fareClass);
                String number = flight.flight().number();
                if (index < 0) {
                    throw new ReservationException("Flight " + number + " has no class " + fareClass + " in " + request.cabin().label());
                }
                if (flight.status() != FlightStatus.SCHEDULED || !onSale(flight, now)) {
                    throw new ReservationException(whyNot(flight, request.cabin(), party, now));
                }
                FareBucket bucket = inventory.buckets().get(index);
                if (!bucket.onSale(now, flight.flight().departure())) {
                    throw new ReservationException("Class " + fareClass + " is no longer sold for flight " + number);
                }
                roomEverywhere &= rule.bucket(flight, request.cabin(), seatsOn(flight, party), infantsOn(flight, party), now).isPresent();
                legs.add(new PricedLeg(flight.flight(), request.cabin(), fareClass,
                        inventory.available(index, now, flight.flight().departure()), bucket.price(), bucket.refundable()));
            }
            if (roomEverywhere) {
                throw new ReservationException("Class " + fareClass + " has seats on every flight: book it instead");
            }
            Itinerary itinerary = search.itinerary(legs, party);
            if (itinerary.total().compareTo(request.acceptedTotal()) > 0) {
                throw new PriceChangedException(itinerary.total());
            }
            for (int i = 0; i < flights.size(); i++) {
                booking.segments.add(Segment.priced(flights.get(i), legs.get(i), party, settings.pricing()));
            }
            booking.total = itinerary.total();
            booking.status = BookingStatus.WAITLISTED;
            booking.waitlistedAt = now;
            for (FlightInventory flight : flights) {
                waitlists.computeIfAbsent(flight.id(), id -> ConcurrentHashMap.newKeySet()).add(booking.locator);
            }
            bookings.put(booking.locator, booking);
            tell(booking, "Booking " + booking.locator + " is on the waitlist for class " + fareClass + " at " + booking.total);
            return booking;
        });
    }

    private Released cancelHeldOrTicketed(Booking booking) {
        Instant now = clock.instant();
        boolean ticketed = booking.status == BookingStatus.TICKETED;
        boolean freeWindow = !now.isAfter(booking.createdAt.plus(settings.freeCancellation()))
                && !booking.createdAt.plus(settings.freeCancellationLead()).isAfter(booking.firstDeparture());
        boolean cancelledByAirline = booking.segments.stream()
                .anyMatch(segment -> segment.active && segment.flight.status() == FlightStatus.CANCELLED);
        Money refund = Money.ZERO;
        List<FlightInventory> released = new ArrayList<>();
        for (Segment segment : booking.segments) {
            if (!segment.active || segment.flight.status() == FlightStatus.CLOSED) {
                continue;
            }
            if (ticketed) {
                boolean inFull = freeWindow || cancelledByAirline || segment.refundable;
                refund = refund.plus(inFull ? segment.value() : segment.taxTotal());
            }
            release(booking, segment);
            released.add(segment.flight);
        }
        if (released.isEmpty()) {
            throw new ReservationException("Booking " + booking.locator + " has no flights left to cancel");
        }
        refund = Money.min(refund, booking.paid.minus(booking.refunded));
        booking.refunded = booking.refunded.plus(refund);
        booking.status = BookingStatus.CANCELLED;
        tell(booking, "Booking " + booking.locator + " is cancelled" + (refund.isPositive() ? "; refund " + refund : ""));
        return new Released(view(booking), refund, released);
    }

    private List<FlightInventory> expire(Booking booking) {
        List<FlightInventory> released = new ArrayList<>();
        for (Segment segment : booking.segments) {
            if (segment.active && segment.flight.status() != FlightStatus.CLOSED) {
                release(booking, segment);
                released.add(segment.flight);
            }
        }
        booking.status = BookingStatus.EXPIRED;
        tell(booking, "Booking " + booking.locator + " was not paid in time; its seats were released");
        return released;
    }

    private void clearWaitlist(FlightInventory flight) {
        Set<String> waiting = waitlists.get(flight.id());
        if (waiting == null || waiting.isEmpty() || flight.status() != FlightStatus.SCHEDULED) {
            return;
        }
        List<Booking> queue = waiting.stream().map(bookings::get).filter(Objects::nonNull).sorted(WAITLIST_ORDER).toList();
        for (Booking booking : queue) {
            lockedBooking(booking, () -> clear(booking));
        }
    }

    /** Sells every flight of a waitlisted booking in its class if all of them have room; otherwise nothing. */
    private boolean clear(Booking booking) {
        if (booking.status != BookingStatus.WAITLISTED) {
            return false;
        }
        Instant now = clock.instant();
        for (Segment segment : booking.segments) {
            SeatRule rule = SeatRule.fareClass(segment.fareClass, settings.salesCutoff());
            if (rule.bucket(segment.flight, segment.cabin, segment.seated, segment.infants, now).isEmpty()) {
                return false;
            }
        }
        for (Segment segment : booking.segments) {
            sell(booking, segment);
        }
        leaveWaitlist(booking);
        booking.status = BookingStatus.HELD;
        booking.holdUntil = earlier(now.plus(settings.waitlistHoldTime()), booking.firstDeparture().minus(settings.salesCutoff()));
        tell(booking, "Booking " + booking.locator + " cleared the waitlist: pay " + booking.total + " by "
                + TIME.format(booking.holdUntil) + " to keep it");
        return true;
    }

    /** A waitlist request whose flight or class has stopped selling can never clear, so it ends now, not at the gate. */
    private boolean endIfUnsellable(Booking booking, Instant now) {
        if (booking.status != BookingStatus.WAITLISTED) {
            return false;
        }
        for (Segment segment : booking.segments) {
            FlightInventory flight = segment.flight;
            String number = flight.flight().number();
            String reason = null;
            if (flight.status() != FlightStatus.SCHEDULED || !onSale(flight, now)) {
                reason = "Sales for flight " + number + " have closed";
            } else if (!flight.cabin(segment.cabin).buckets().get(segment.bucket).onSale(now, flight.flight().departure())) {
                reason = "Class " + segment.fareClass + " is no longer sold for flight " + number;
            }
            if (reason != null) {
                leaveWaitlist(booking);
                booking.status = BookingStatus.EXPIRED;
                tell(booking, reason + ", so waitlist request " + booking.locator + " has ended");
                return true;
            }
        }
        return false;
    }

    private void leaveWaitlist(Booking booking) {
        for (FlightInventory flight : booking.flights()) {
            Set<String> waiting = waitlists.get(flight.id());
            if (waiting != null) {
                waiting.remove(booking.locator);
            }
        }
    }

    private Booking newBooking(List<Passenger> party) {
        String locator;
        do {
            locator = locators.next();
        } while (!usedLocators.add(locator));
        return new Booking(locator, party, clock.instant(), sequence.incrementAndGet());
    }

    private List<FlightInventory> flights(List<String> ids) {
        return ids.stream().map(catalog::flight).toList();
    }

    /**
     * The flights must follow on from each other: each leaves from where the previous one lands, no sooner than the
     * airport's minimum connection time. A long gap is a stopover (a round trip is two journeys in one booking).
     */
    private void checkTrip(List<FlightInventory> flights, List<Passenger> party) {
        if (flights.isEmpty() || flights.size() > MAX_FLIGHTS) {
            throw new ReservationException("A booking holds 1 to " + MAX_FLIGHTS + " flights");
        }
        if (flights.stream().map(FlightInventory::id).distinct().count() < flights.size()) {
            throw new ReservationException("A flight appears twice in this trip");
        }
        for (int i = 1; i < flights.size(); i++) {
            Flight previous = flights.get(i - 1).flight();
            Flight next = flights.get(i).flight();
            if (!previous.destination().equals(next.origin())) {
                throw new ReservationException("Flight " + next.number() + " does not leave from " + previous.destination().code()
                        + ", where flight " + previous.number() + " lands");
            }
            Duration minimum = previous.destination().minimumConnection();
            if (Duration.between(previous.arrival(), next.departure()).compareTo(minimum) < 0) {
                throw new ReservationException("The connection at " + previous.destination().code() + " is shorter than the "
                        + minimum.toMinutes() + " minute minimum");
            }
        }
        for (FlightInventory flight : flights) {
            Passenger.checkParty(party, flight.flight().date());
        }
    }

    private String whyNot(FlightInventory flight, Cabin cabin, List<Passenger> party, Instant now) {
        String name = "Flight " + flight.flight().number();
        return switch (flight.status()) {
            case CANCELLED -> name + " is cancelled";
            case CLOSED -> name + " has left";
            case SCHEDULED -> {
                if (!onSale(flight, now)) {
                    yield "Sales for flight " + flight.flight().number() + " have closed";
                }
                if (flight.infantRoom() < infantsOn(flight, party)) {
                    yield name + " has no room for another infant";
                }
                yield name + " has no seats left in " + cabin.label() + " for " + seatsOn(flight, party)
                        + (seatsOn(flight, party) == 1 ? " traveller" : " travellers");
            }
        };
    }

    private boolean onSale(FlightInventory flight, Instant now) {
        return now.isBefore(flight.flight().departure().minus(settings.salesCutoff()));
    }

    /** Check-in and seat changes are still possible: the flight is going, and check-in has not closed. */
    boolean changesOpen(FlightInventory flight) {
        return flight.status() == FlightStatus.SCHEDULED
                && clock.instant().isBefore(flight.flight().departure().minus(settings.checkInCloses()));
    }

    private static int seatsOn(FlightInventory flight, List<Passenger> party) {
        LocalDate date = flight.flight().date();
        return (int) party.stream().filter(passenger -> passenger.typeOn(date).needsSeat()).count();
    }

    private static int infantsOn(FlightInventory flight, List<Passenger> party) {
        return party.size() - seatsOn(flight, party);
    }

    private static Instant earlier(Instant a, Instant b) {
        return a.isBefore(b) ? a : b;
    }

    // ---- Shared with departure control and disruption handling ------------------------------------------------------

    FlightCatalog catalog() {
        return catalog;
    }

    AirlineSettings settings() {
        return settings;
    }

    Clock clock() {
        return clock;
    }

    Booking lookup(String locator) {
        Booking booking = bookings.get(locator);
        if (booking == null) {
            throw new ReservationException("Booking " + locator + " not found");
        }
        return booking;
    }

    /** Runs the action holding only the booking's lock. */
    <T> T read(Booking booking, Supplier<T> action) {
        booking.lock.lock();
        try {
            return action.get();
        } finally {
            booking.lock.unlock();
        }
    }

    /** Runs the action holding the bookings' locks (by locator), then the flights' locks (by id). */
    <T> T locked(Collection<Booking> lockBookings, Collection<FlightInventory> lockFlights, Supplier<T> action) {
        List<ReentrantLock> locks = new ArrayList<>();
        lockBookings.stream().distinct().sorted(Comparator.comparing((Booking booking) -> booking.locator))
                .forEach(booking -> locks.add(booking.lock));
        lockFlights.stream().distinct().sorted(Comparator.comparing(FlightInventory::id))
                .forEach(flight -> locks.add(flight.lock()));
        int held = 0;
        try {
            for (ReentrantLock lock : locks) {
                lock.lock();
                held++;
            }
            return action.get();
        } finally {
            for (int i = held - 1; i >= 0; i--) {
                locks.get(i).unlock();
            }
        }
    }

    /** Locks the booking, then every flight it holds or waits for (the list cannot change once the booking is locked). */
    <T> T lockedBooking(Booking booking, Supplier<T> action) {
        booking.lock.lock();
        try {
            return locked(List.of(), booking.flights(), action);
        } finally {
            booking.lock.unlock();
        }
    }

    /**
     * Locks every booking holding seats on the flight, then the flight. A booking may join between reading the
     * passenger list and locking it, so the list is read again under the locks and the whole thing retried if it moved.
     */
    <T> T lockedWithPassengers(FlightInventory flight, Function<List<Booking>, T> action) {
        while (true) {
            Set<String> snapshot;
            flight.lock().lock();
            try {
                snapshot = Set.copyOf(flight.bookings());
            } finally {
                flight.lock().unlock();
            }
            List<Booking> passengers = snapshot.stream().sorted().map(this::lookup).toList();
            List<T> result = new ArrayList<>(1);
            boolean done = locked(passengers, List.of(flight), () -> {
                if (!flight.bookings().equals(snapshot)) {
                    return false;
                }
                result.add(action.apply(passengers));
                return true;
            });
            if (done) {
                return result.getFirst();
            }
        }
    }

    void sell(Booking booking, Segment segment) {
        FlightInventory flight = segment.flight;
        flight.cabin(segment.cabin).sell(segment.bucket, segment.seated);
        flight.addInfants(segment.infants);
        flight.addBooking(booking.locator);
        segment.active = true;
    }

    void release(Booking booking, Segment segment) {
        if (!segment.active) {
            return;
        }
        FlightInventory flight = segment.flight;
        flight.cabin(segment.cabin).release(segment.bucket, segment.seated);
        flight.removeInfants(segment.infants);
        freeSeats(booking, segment);
        segment.active = false;
        flight.removeBooking(booking.locator);
    }

    void freeSeats(Booking booking, Segment segment) {
        segment.seats.forEach((passengerId, seat) -> segment.flight.freeSeat(seat, holder(booking, passengerId)));
        segment.seats.clear();
    }

    /** Passengers on the flight who need a seat and have none yet. */
    List<Passenger> withoutSeats(Booking booking, Segment segment) {
        LocalDate date = segment.flight.flight().date();
        return booking.passengers.stream()
                .filter(passenger -> passenger.typeOn(date).needsSeat() && !segment.seats.containsKey(passenger.id()))
                .toList();
    }

    /** Passengers on the flight who need a seat. */
    List<Passenger> seatedPassengers(Booking booking, Segment segment) {
        LocalDate date = segment.flight.flight().date();
        return booking.passengers.stream().filter(passenger -> passenger.typeOn(date).needsSeat()).toList();
    }

    /** Free seats in a cabin for these passengers, side by side where possible. */
    Optional<List<Seat>> seatsFor(Booking booking, Segment segment, Cabin cabin, List<Passenger> passengers) {
        List<Boolean> exitAllowed = passengers.stream().map(passenger -> exitAllowed(booking, segment, passenger)).toList();
        return SeatAllocator.together(segment.flight.freeSeats(cabin), exitAllowed);
    }

    void assignSeats(Booking booking, Segment segment, List<Passenger> passengers, List<Seat> seats) {
        for (int i = 0; i < passengers.size(); i++) {
            String passengerId = passengers.get(i).id();
            segment.flight.assignSeat(seats.get(i).code(), holder(booking, passengerId));
            segment.seats.put(passengerId, seats.get(i).code());
        }
    }

    /** Gives everyone still without a seat a seat, together; false (and nothing changed) if they do not all fit. */
    boolean seatTogether(Booking booking, Segment segment) {
        List<Passenger> missing = withoutSeats(booking, segment);
        if (missing.isEmpty()) {
            return true;
        }
        Optional<List<Seat>> seats = seatsFor(booking, segment, segment.cabin, missing);
        seats.ifPresent(chosen -> assignSeats(booking, segment, missing, chosen));
        return seats.isPresent();
    }

    boolean exitAllowed(Booking booking, Segment segment, Passenger passenger) {
        LocalDate date = segment.flight.flight().date();
        return passenger.ageOn(date) >= 15 && !lapHolders(booking, date).contains(passenger.id());
    }

    /** Lap infants go with adults in the order the travellers were listed: first infant, first adult, and so on. */
    static Set<String> lapHolders(Booking booking, LocalDate date) {
        long infants = booking.passengers.stream().filter(p -> p.typeOn(date) == PassengerType.INFANT).count();
        return booking.passengers.stream().filter(p -> p.typeOn(date) == PassengerType.ADULT).limit(infants)
                .map(Passenger::id).collect(Collectors.toSet());
    }

    static String holder(Booking booking, String passengerId) {
        return booking.locator + "/" + passengerId;
    }

    void clearWaitlists(Collection<FlightInventory> flights) {
        new LinkedHashSet<>(flights).forEach(this::clearWaitlist);
    }

    /** Ends every waitlist request on a flight that left or was cancelled; returns their locators. */
    List<String> endWaitlist(FlightInventory flight, BookingStatus status, String message) {
        Set<String> waiting = waitlists.get(flight.id());
        if (waiting == null) {
            return List.of();
        }
        List<String> ended = new ArrayList<>();
        for (String locator : new TreeSet<>(waiting)) {
            Booking booking = bookings.get(locator);
            if (booking != null && lockedBooking(booking, () -> {
                if (booking.status != BookingStatus.WAITLISTED) {
                    return false;
                }
                leaveWaitlist(booking);
                booking.status = status;
                tell(booking, message);
                return true;
            })) {
                ended.add(locator);
            }
        }
        return ended;
    }

    /** The last flight of the journey containing segment {@code from}: a gap longer than the longest layover ends it. */
    int journeyEnd(Booking booking, int from) {
        int to = from;
        while (to + 1 < booking.segments.size()) {
            Flight current = booking.segments.get(to).flight.flight();
            Flight next = booking.segments.get(to + 1).flight.flight();
            if (Duration.between(current.arrival(), next.departure()).compareTo(settings.limits().maxLayover()) > 0) {
                break;
            }
            to++;
        }
        return to;
    }

    /**
     * Moves a booking off a cancelled flight, or a flight it was offloaded from, onto the soonest-arriving
     * alternative for the rest of that journey, in the same cabin, using any unsold seat whatever its class, and any
     * later flight of the trip that still goes. The new flights must still arrive in time for the next journey.
     * Searches without locks, then locks the booking and the old and new flights and re-checks; if the booking changed
     * or the seats went meanwhile, it tries again.
     */
    RebookOutcome rebook(Booking booking, FlightInventory disrupted, String reason) {
        for (int attempt = 0; attempt < 5; attempt++) {
            RebookPlan plan = lockedBooking(booking, () -> plan(booking, disrupted));
            if (plan == null) {
                return new RebookOutcome(false, null);
            }
            SeatRule rule = rebookingRule(plan);
            Optional<Itinerary> choice = search.search(plan.origin(), plan.destination(), plan.earliest(),
                            plan.earliest().plus(settings.rebookingWindow()), plan.cabin(), booking.passengers, rule).stream()
                    .filter(option -> plan.arriveBy() == null || !option.arrival()
                            .plus(plan.destination().minimumConnection()).isAfter(plan.arriveBy()))
                    .min(ConnectionSearch.EARLIEST_ARRIVAL);
            if (choice.isEmpty()) {
                return new RebookOutcome(true, null);
            }
            List<FlightInventory> added = flights(choice.get().flightIds());
            List<FlightInventory> involved = new ArrayList<>(added);
            plan.segments().subList(plan.from(), plan.to() + 1).forEach(segment -> involved.add(segment.flight));
            List<FlightInventory> freed = new ArrayList<>();
            if (locked(List.of(booking), involved, () -> move(booking, plan, rule, added, reason, freed))) {
                clearWaitlists(freed);
                return new RebookOutcome(true, choice.get());
            }
        }
        return new RebookOutcome(true, null);
    }

    /** Flights of the trip that still go keep their place in it; any other flight needs unsold seats. */
    private SeatRule rebookingRule(RebookPlan plan) {
        SeatRule protection = SeatRule.protection(settings.checkInCloses());
        return (flight, cabin, seats, infants, now) ->
                plan.kept().containsKey(flight) && flight.status() == FlightStatus.SCHEDULED
                        ? OptionalInt.of(0) : protection.bucket(flight, cabin, seats, infants, now);
    }

    private RebookPlan plan(Booking booking, FlightInventory disrupted) {
        if (!HOLDING.contains(booking.status)) {
            return null;
        }
        int from = booking.indexOf(disrupted);
        if (from < 0) {
            return null;
        }
        Segment segment = booking.segments.get(from);
        boolean disruptedHere = disrupted.status() == FlightStatus.CANCELLED
                || (disrupted.status() == FlightStatus.CLOSED && !segment.active && segment.status == CouponStatus.CHECKED_IN);
        if (!disruptedHere) {
            return null;
        }
        int to = journeyEnd(booking, from);
        Flight start = segment.flight.flight();
        Flight end = booking.segments.get(to).flight.flight();
        Instant earliest = from == 0 ? start.departure()
                : booking.segments.get(from - 1).flight.flight().arrival().plus(start.origin().minimumConnection());
        Instant arriveBy = to + 1 < booking.segments.size() ? booking.segments.get(to + 1).flight.flight().departure() : null;
        Map<FlightInventory, Segment> kept = booking.segments.subList(from, to + 1).stream()
                .filter(later -> later.active && later.cabin == segment.cabin && later.flight.status() == FlightStatus.SCHEDULED)
                .collect(Collectors.toMap(later -> later.flight, Function.identity()));
        return new RebookPlan(List.copyOf(booking.segments), from, to, start.origin(), end.destination(), earliest,
                arriveBy, segment.cabin, kept);
    }

    /**
     * Swaps the planned part of the trip for the new flights; false, and nothing changed, if the booking changed or
     * the seats went since the search.
     */
    private boolean move(Booking booking, RebookPlan plan, SeatRule rule, List<FlightInventory> added, String reason,
                         List<FlightInventory> freed) {
        Instant now = clock.instant();
        if (!booking.segments.equals(plan.segments()) || !HOLDING.contains(booking.status)
                || plan.kept().values().stream().anyMatch(segment -> !segment.active)
                || added.stream().anyMatch(flight -> rule.bucket(flight, plan.cabin(), seatsOn(flight, booking.passengers),
                        infantsOn(flight, booking.passengers), now).isEmpty())) {
            return false;
        }
        List<Segment> replaced = List.copyOf(booking.segments.subList(plan.from(), plan.to() + 1));
        Map<FlightInventory, Map<String, String>> seatsBefore = new HashMap<>();
        for (Segment segment : replaced) {
            if (segment.active) {
                seatsBefore.put(segment.flight, Map.copyOf(segment.seats));
                release(booking, segment);
            }
        }
        Segment first = replaced.getFirst();
        int legs = added.size();
        Map<String, List<Money>> fareShares = new HashMap<>();
        Map<String, List<Money>> taxShares = new HashMap<>();
        for (Passenger passenger : booking.passengers) {
            Money fare = Money.ZERO;
            Money tax = Money.ZERO;
            for (Segment segment : replaced) {
                fare = fare.plus(segment.fares.get(passenger.id()));
                tax = tax.plus(segment.taxes.get(passenger.id()));
            }
            fareShares.put(passenger.id(), fare.split(legs));
            taxShares.put(passenger.id(), tax.split(legs));
        }
        List<Segment> fresh = new ArrayList<>();
        for (int i = 0; i < legs; i++) {
            Map<String, Money> fares = new LinkedHashMap<>();
            Map<String, Money> taxes = new LinkedHashMap<>();
            for (Passenger passenger : booking.passengers) {
                fares.put(passenger.id(), fareShares.get(passenger.id()).get(i));
                taxes.put(passenger.id(), taxShares.get(passenger.id()).get(i));
            }
            Segment segment = Segment.rebooked(added.get(i), plan.cabin(), first.fareClass, first.refundable, fares, taxes,
                    booking.passengers);
            sell(booking, segment);
            Segment kept = plan.kept().get(segment.flight);
            if (kept != null) {
                keepCheckIn(booking, kept, seatsBefore.get(kept.flight), segment);
            }
            fresh.add(segment);
        }
        booking.segments.subList(plan.from(), plan.to() + 1).clear();
        booking.segments.addAll(plan.from(), fresh);
        seatsBefore.keySet().stream()
                .filter(flight -> flight.status() == FlightStatus.SCHEDULED).forEach(freed::add);
        tell(booking, reason + ": you are now on " + fresh.stream().map(segment -> segment.flight.id())
                .collect(Collectors.joining(" + ")));
        return true;
    }

    /** A flight that stays in a rerouted trip keeps its seats and check-in, so boarding passes stay good. */
    private void keepCheckIn(Booking booking, Segment before, Map<String, String> seats, Segment after) {
        seats.forEach((passengerId, seat) -> after.flight.assignSeat(seat, holder(booking, passengerId)));
        after.seats.putAll(seats);
        after.status = before.status;
        after.checkInSequence = before.checkInSequence;
        after.volunteer = before.volunteer;
    }

    /** Cancels what is left of a trip the airline cannot fly, refunding every unflown flight in full. */
    void cancelInvoluntarily(Booking booking, String reason) {
        Released outcome = lockedBooking(booking, () -> {
            if (!HOLDING.contains(booking.status)) {
                return null;
            }
            boolean ticketed = booking.status == BookingStatus.TICKETED;
            Money refund = Money.ZERO;
            List<FlightInventory> released = new ArrayList<>();
            for (Segment segment : booking.segments) {
                if (segment.status != CouponStatus.OPEN && segment.status != CouponStatus.CHECKED_IN) {
                    continue;
                }
                if (ticketed) {
                    refund = refund.plus(segment.value());
                }
                if (segment.active) {
                    release(booking, segment);
                    released.add(segment.flight);
                }
            }
            refund = Money.min(refund, booking.paid.minus(booking.refunded));
            booking.refunded = booking.refunded.plus(refund);
            booking.status = BookingStatus.CANCELLED;
            tell(booking, reason + (refund.isPositive() ? "; refund " + refund : ""));
            return new Released(view(booking), refund, released);
        });
        if (outcome == null) {
            return;
        }
        refund("refund-" + booking.locator, outcome.refund());
        clearWaitlists(outcome.flights());
    }

    /** After a no-show, gives up the booking's later flights so their seats can be sold again. */
    List<FlightInventory> releaseOnward(Booking booking, FlightInventory missed) {
        return lockedBooking(booking, () -> {
            int index = booking.indexOf(missed);
            if (index < 0 || booking.segments.get(index).status != CouponStatus.NO_SHOW) {
                return List.<FlightInventory>of();
            }
            List<FlightInventory> freed = new ArrayList<>();
            for (Segment segment : booking.segments.subList(index + 1, booking.segments.size())) {
                if (segment.active && segment.flight.status() == FlightStatus.SCHEDULED) {
                    release(booking, segment);
                    segment.status = CouponStatus.FORFEITED;
                    freed.add(segment.flight);
                }
            }
            if (!freed.isEmpty()) {
                tell(booking, "You did not board flight " + missed.flight().number() + ", so your later flights were cancelled");
            }
            return freed;
        });
    }

    void compensate(Booking booking, Money amount, String message) {
        read(booking, () -> {
            booking.compensation = booking.compensation.plus(amount);
            tell(booking, message);
            return null;
        });
    }

    void tell(Booking booking, String message) {
        booking.note(message);
        notifier.send(booking.locator, message);
    }

    BookingView view(Booking booking) {
        List<SegmentView> segments = booking.segments.stream()
                .map(segment -> new SegmentView(segment.flight.id(), segment.flight.flight().origin().code(),
                        segment.flight.flight().destination().code(), segment.flight.flight().departure(),
                        segment.flight.flight().arrival(), segment.cabin, segment.fareClass, segment.active,
                        segment.status, Collections.unmodifiableMap(new LinkedHashMap<>(segment.seats))))
                .toList();
        return new BookingView(booking.locator, booking.status, booking.passengers, segments, booking.total, booking.paid,
                booking.refunded, booking.compensation, booking.holdUntil,
                Collections.unmodifiableMap(new LinkedHashMap<>(booking.tickets)), List.copyOf(booking.history));
    }
}
