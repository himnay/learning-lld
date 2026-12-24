package com.lld.hotel.booking;

import com.lld.hotel.HotelException;
import com.lld.hotel.housekeeping.Housekeeping;
import com.lld.hotel.inventory.RoomInventory;
import com.lld.hotel.model.DateRange;
import com.lld.hotel.model.Feature;
import com.lld.hotel.model.Guest;
import com.lld.hotel.model.Money;
import com.lld.hotel.model.Room;
import com.lld.hotel.model.RoomStatus;
import com.lld.hotel.model.RoomType;
import com.lld.hotel.payment.PaymentDeclinedException;
import com.lld.hotel.payment.PaymentGateway;
import com.lld.hotel.pricing.PricingEngine;
import com.lld.hotel.pricing.Quote;
import com.lld.hotel.pricing.RatePlan;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Queue;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedDeque;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.BiConsumer;
import java.util.function.Supplier;
import java.util.function.UnaryOperator;

/**
 * The hotel's front office: search, holds, confirmation, changes and cancellation; check-in with room
 * assignment, upgrades and relocation; folios and check-out; the night audit; housekeeping and repairs.
 *
 * <p>Concurrency: inventory is locked per room type, each booking has its own lock, rooms change by
 * compare-and-set and one night audit runs at a time. Locks are always taken in the order audit, booking,
 * then waiting queue, inventory, housekeeping or room, so they cannot deadlock.
 *
 * <p>Payments: the provider may act and its answer still get lost. A payment the guest is waiting for is then
 * undone later ({@link #pay}); one the guest does not wait for is sent again until it is confirmed
 * ({@link #send}). Both are safe because every request can be repeated without a second effect.
 *
 * <p>Dates: a business date, not the wall clock, decides which night it is. The night audit closes the day
 * (at 2 a.m. it is still "yesterday") and moves the business date on.
 */
public final class HotelService {

    private static final System.Logger LOG = System.getLogger(HotelService.class.getName());

    private record Claim(Object request, CompletableFuture<List<Booking>> result) { }

    private record AuditStep(int nights, boolean noShow, boolean relocated, boolean overstay) {
        static final AuditStep NOTHING = new AuditStep(0, false, false, false);
    }

    private enum Offered { GONE, ROOM_TAKEN, HOUSED }

    private final HotelSettings settings;
    private final Clock clock;
    private final PricingEngine pricing;
    private final PaymentGateway payments;
    private final Notifier notifier;
    private final RoomAssigner assigner;
    private final Housekeeping housekeeping = new Housekeeping();

    private final Map<String, RoomInventory> inventories = new ConcurrentHashMap<>();
    private final Map<String, Room> rooms = new ConcurrentHashMap<>();
    private final Map<String, Booking> bookings = new ConcurrentHashMap<>();
    private final Map<String, Claim> claims = new ConcurrentHashMap<>();
    private final Map<String, Deque<String>> waiting = new ConcurrentHashMap<>();
    private final Map<String, LocalDate> outOfOrderUntil = new ConcurrentHashMap<>();
    private final Queue<Runnable> unconfirmedPayments = new ConcurrentLinkedQueue<>();
    private final Object maintenance = new Object();
    private final AtomicLong bookingNumbers = new AtomicLong(1000);
    private final AtomicLong groupNumbers = new AtomicLong();
    private final ReentrantLock audit = new ReentrantLock();
    private volatile LocalDate businessDate;

    public HotelService(HotelSettings settings, Clock clock, PricingEngine pricing, PaymentGateway payments,
                        Notifier notifier, RoomAssigner assigner) {
        this.settings = settings;
        this.clock = clock;
        this.pricing = pricing;
        this.payments = payments;
        this.notifier = notifier;
        this.assigner = assigner;
        this.businessDate = LocalDate.ofInstant(clock.instant(), settings.zone());
    }

    // ---------------------------------------------------------------- set-up

    /** {@code overbookingPercent}: how far beyond its rooms the type may be sold, for expected no-shows. */
    public RoomType addRoomType(RoomType type, int overbookingPercent) {
        if (inventories.putIfAbsent(type.code(), new RoomInventory(type, overbookingPercent)) != null) {
            throw new IllegalArgumentException("Room type " + type.code() + " already exists");
        }
        return type;
    }

    public Room addRoom(String number, int floor, String typeCode, Feature... features) {
        RoomInventory inventory = inventory(typeCode);
        Room room = new Room(number, floor, inventory.type(), Set.of(features));
        if (rooms.putIfAbsent(number, room) != null) {
            throw new IllegalArgumentException("Room " + number + " already exists");
        }
        inventory.addRoom();
        return room;
    }

    // ---------------------------------------------------------------- search and booking

    /** Room types that sleep the party and have {@code roomsWanted} rooms on every night, cheapest first. */
    public List<Offer> search(DateRange stay, int guests, int roomsWanted) {
        if (guests < 1 || roomsWanted < 1) {
            throw new HotelException("Search for at least one guest and one room");
        }
        validateStay(stay);
        List<Offer> offers = new ArrayList<>();
        for (RoomInventory inventory : inventories.values()) {
            RoomType type = inventory.type();
            int left = inventory.available(stay);
            if (type.maxGuests() >= guests && left >= roomsWanted) {
                List<Quote> prices = Arrays.stream(RatePlan.values())
                        .map(plan -> quote(type, stay, plan))
                        .sorted(Comparator.comparing(Quote::total))
                        .toList();
                offers.add(new Offer(type, left, prices));
            }
        }
        offers.sort(Comparator.comparing((Offer offer) -> offer.cheapest().total())
                .thenComparing(offer -> offer.type().code()));
        return offers;
    }

    /**
     * Holds a room of the type for every night and locks today's price for {@link HotelSettings#holdTime()},
     * long enough to enter card details. Retrying with the same key returns the same booking.
     */
    public Booking hold(HoldRequest request) {
        return once(request.idempotencyKey(), request, () -> {
            RoomInventory inventory = inventory(request.roomType());
            RoomType type = inventory.type();
            validateStay(request.stay());
            if (request.guests() > type.maxGuests()) {
                throw new HotelException("A " + type.name() + " sleeps at most " + type.maxGuests());
            }
            Quote quote = quote(type, request.stay(), request.plan());
            if (!inventory.tryReserve(request.stay())) {
                throw new HotelException("Sorry, no " + type.name() + " is left for " + request.stay());
            }
            return List.of(open(null, request.guest(), quote, request.guests(), request.preferences()));
        }).getFirst();
    }

    /**
     * Holds several rooms all or nothing. Each type is reserved under its own lock; if one type runs short,
     * the rooms already taken are given back (a compensating action) instead of locking every type at once.
     */
    public List<Booking> holdGroup(GroupRequest request) {
        return once(request.idempotencyKey(), request, () -> {
            validateStay(request.stay());
            List<RoomInventory> reserved = new ArrayList<>();
            List<Quote> quotes = new ArrayList<>();
            try {
                for (Map.Entry<String, Integer> wanted : request.rooms().entrySet()) {
                    RoomInventory inventory = inventory(wanted.getKey());
                    Quote quote = quote(inventory.type(), request.stay(), request.plan());
                    for (int i = 0; i < wanted.getValue(); i++) {
                        if (!inventory.tryReserve(request.stay())) {
                            throw new HotelException("Sorry, there are not enough " + inventory.type().name()
                                    + " rooms for the group; nothing was held");
                        }
                        reserved.add(inventory);
                        quotes.add(quote);
                    }
                }
            } catch (RuntimeException e) {
                reserved.forEach(inventory -> inventory.release(request.stay()));
                throw e;
            }
            String groupId = "G" + groupNumbers.incrementAndGet();
            return quotes.stream().map(quote -> open(groupId, request.guest(), quote, 1, Set.of())).toList();
        });
    }

    /**
     * Confirms a held booking. Prepaid plans charge the whole stay; flexible ones hold the most the
     * cancellation policy could charge, so a late cancellation or no-show can be collected.
     */
    public Booking confirm(String bookingId, String cardToken) {
        Booking booking = booking(bookingId);
        return booking.locked(() -> {
            if (booking.status() == BookingStatus.CONFIRMED) {
                return booking; // a retry of a confirmation that went through
            }
            if (booking.status() == BookingStatus.EXPIRED) {
                throw new HotelException("Your hold has expired; please search again");
            }
            requireStatus(booking, BookingStatus.HELD, "confirmed");
            if (holdExpired(booking)) {
                expire(booking);
                throw new HotelException("Your hold has expired; please search again");
            }
            Quote quote = booking.quote();
            if (booking.plan().prepaid()) {
                String paymentId = charge(booking, cardToken, quote.total());
                booking.prepaidBy(paymentId, cardToken);
                booking.post(businessDate, Folio.Kind.PAYMENT, "Prepayment", quote.total().negate());
            } else {
                Money guarantee = booking.plan().cancellation().maxPenalty(quote);
                String authorization = authorize(booking, cardToken, guarantee);
                booking.guaranteedBy(authorization, guarantee, cardToken);
            }
            booking.moveTo(BookingStatus.CONFIRMED);
            tell(booking.guest(), "Booking " + bookingId + " confirmed: " + booking.stayType().name()
                    + ", " + booking.stay() + ", " + quote.total() + " (" + booking.plan().label() + ")");
            return booking;
        });
    }

    /** Releases holds whose time is up; returns how many. Also runs inside every night audit. */
    public int expireHolds() {
        int expired = 0;
        for (Booking booking : bookings.values()) {
            if (booking.status() == BookingStatus.HELD && holdExpired(booking)) {
                expired += booking.locked(() -> {
                    if (booking.status() != BookingStatus.HELD || !holdExpired(booking)) {
                        return 0; // confirmed or cancelled while we were getting the lock
                    }
                    expire(booking);
                    return 1;
                });
            }
        }
        return expired;
    }

    /** Repeats payments the provider has not confirmed. Run every minute, and inside every night audit. */
    public void retryPayments() {
        unconfirmedPayments.removeIf(HotelService::confirmed);
    }

    /** Cancels under the rate plan's policy. Cancelling twice returns the first result and charges once. */
    public Cancellation cancel(String bookingId) {
        Booking booking = booking(bookingId);
        return booking.locked(() -> {
            switch (booking.status()) {
                case CANCELLED -> {
                    return booking.cancellation();
                }
                case HELD -> {
                    inventory(booking.stayType()).release(booking.stay());
                    return cancelled(booking, new Cancellation(Money.ZERO, Money.ZERO));
                }
                case CONFIRMED -> {
                    // carry on below
                }
                default -> throw new HotelException("Booking " + bookingId + " is " + booking.status().label()
                        + " and cannot be cancelled");
            }
            Money penalty = booking.plan().cancellation().penalty(now(), arrival(booking.stay()), booking.quote());
            Money refunded = settlePenalty(booking, penalty, "Cancellation fee");
            inventory(booking.stayType()).release(booking.stay());
            leaveQueue(booking);
            cancelled(booking, new Cancellation(penalty, refunded));
            tell(booking.guest(), "Booking " + bookingId + " cancelled"
                    + (penalty.isZero() ? " free of charge" : "; cancellation fee " + penalty));
            return booking.cancellation();
        });
    }

    /**
     * Moves a flexible booking to new dates while free cancellation still applies. The new dates are taken
     * and the old ones freed in one step, so the booking is never left with neither; a new card hold is
     * placed first and voided if the dates turn out to be full.
     */
    public Booking changeDates(String bookingId, DateRange newStay) {
        Booking booking = booking(bookingId);
        return booking.locked(() -> {
            requireStatus(booking, BookingStatus.CONFIRMED, "changed");
            if (booking.plan().prepaid()) {
                throw new HotelException("Non-refundable bookings cannot be changed");
            }
            if (booking.plan().cancellation().penalty(now(), arrival(booking.stay()), booking.quote()).isPositive()) {
                throw new HotelException("Changes are free only while free cancellation applies; please call the hotel");
            }
            validateStay(newStay);
            if (newStay.equals(booking.stay())) {
                return booking;
            }
            RoomType type = booking.stayType();
            DateRange oldStay = booking.stay();
            Quote quote = pricing.price(type, newStay, booking.plan(),
                    night -> inventory(type).occupancyWithout(night, oldStay.includesNight(night) ? 1 : 0));
            Money guarantee = booking.plan().cancellation().maxPenalty(quote);
            String newHold = guarantee.equals(booking.guaranteeAmount()) ? null
                    : authorize(booking, booking.cardToken(), guarantee);
            if (!inventory(type).move(booking.stay(), newStay)) {
                if (newHold != null) {
                    release(newHold);
                }
                throw new HotelException("Sorry, no " + type.name() + " is free for " + newStay
                        + "; your booking is unchanged");
            }
            if (newHold != null) {
                release(booking.guaranteeId());
                booking.guaranteedBy(newHold, guarantee, booking.cardToken());
            }
            booking.reschedule(quote);
            tell(booking.guest(), "Booking " + bookingId + " moved to " + newStay + ", " + quote.total());
            return booking;
        });
    }

    // ---------------------------------------------------------------- front desk

    /**
     * Gives the guest a clean room of the booked type, else a free upgrade into a type with a spare room for
     * every night, else a place in the queue if a room will free up tonight, else (the hotel is oversold) a
     * room at the partner hotel. Guests already waiting for the type come first.
     */
    public CheckInResult checkIn(String bookingId) {
        Booking booking = booking(bookingId);
        return booking.locked(() -> {
            if (booking.status() == BookingStatus.CHECKED_IN) {
                return new CheckInResult.CheckedIn(booking.roomNumber(), booking.stayType(), booking.upgraded());
            }
            requireStatus(booking, BookingStatus.CONFIRMED, "checked in");
            LocalDate arrival = booking.stay().checkIn();
            if (!businessDate.equals(arrival)) {
                throw new HotelException(businessDate.isBefore(arrival) ? "Your stay starts on " + arrival
                        : "This booking was for " + arrival + "; please see the duty manager");
            }
            Deque<String> queue = waiting(booking.stayType());
            synchronized (queue) {
                int position = position(queue, bookingId);
                if (position > 0) {
                    return new CheckInResult.Waiting(position);
                }
                if (queue.isEmpty()) {
                    Optional<Room> room = assign(booking, booking.stayType());
                    if (room.isPresent()) {
                        return checkedIn(booking, room.get());
                    }
                    Optional<CheckInResult> upgrade = upgrade(booking);
                    if (upgrade.isPresent()) {
                        return upgrade.get();
                    }
                }
                if (roomsUsableTonight(booking.stayType()) > queue.size()) {
                    queue.addLast(bookingId);
                    tellStaff(booking.guest().name() + " is waiting for a " + booking.stayType().name());
                    return new CheckInResult.Waiting(queue.size());
                }
            }
            return relocate(booking);
        });
    }

    /** Adds a charge (restaurant, minibar, spa) to the folio of a guest who is staying. */
    public void postCharge(String bookingId, String description, Money amount) {
        if (!amount.isPositive()) {
            throw new HotelException("Charges must be positive; corrections are made by the duty manager");
        }
        Booking booking = booking(bookingId);
        booking.locked(() -> {
            if (booking.status() != BookingStatus.CHECKED_IN) {
                throw new HotelException("Charges can only be added while the guest is staying");
            }
            booking.post(businessDate, Folio.Kind.EXTRA, description, amount);
            return null;
        });
    }

    /**
     * Keeps an in-house guest longer. The extra nights must fit in real rooms, not in the overbooking
     * allowance: a guest who is already here will certainly use them, while the allowance is sized for
     * guests who might not turn up.
     */
    public Booking extendStay(String bookingId, LocalDate newCheckOut) {
        Booking booking = booking(bookingId);
        return booking.locked(() -> {
            requireStatus(booking, BookingStatus.CHECKED_IN, "extended");
            DateRange stay = booking.stay();
            if (!newCheckOut.isAfter(stay.checkOut())) {
                throw new HotelException("The new check-out must be after " + stay.checkOut());
            }
            if (new DateRange(stay.checkIn(), newCheckOut).nightCount() > settings.maxNights()) {
                throw new HotelException("Stays are limited to " + settings.maxNights() + " nights");
            }
            DateRange extra = new DateRange(stay.checkOut(), newCheckOut);
            Quote extraNights = quote(booking.stayType(), extra, booking.plan());
            if (!inventory(booking.stayType()).tryReservePhysical(extra)) {
                throw new HotelException("Sorry, we are full on some of those nights; your check-out stays "
                        + stay.checkOut());
            }
            booking.reschedule(booking.quote().extendedBy(extraNights));
            return booking;
        });
    }

    public Receipt checkOut(String bookingId) {
        return checkOut(bookingId, null);
    }

    /**
     * Settles the folio with {@code cardToken}, or the card on the booking when null, and frees the room.
     * Leaving early frees the unused nights; a flexible rate does not charge them, a non-refundable one does.
     * At least one night is charged. The amount is worked out before charging, so a card that is declined or a
     * provider that does not answer leaves the stay exactly as it was.
     */
    public Receipt checkOut(String bookingId, String cardToken) {
        Booking booking = booking(bookingId);
        return booking.locked(() -> {
            if (booking.status() == BookingStatus.CHECKED_OUT) {
                return booking.receipt();
            }
            requireStatus(booking, BookingStatus.CHECKED_IN, "checked out");
            LocalDate today = businessDate;
            DateRange stay = booking.stay();
            LocalDate firstUnused = today.isBefore(stay.checkOut())
                    ? (today.equals(stay.checkIn()) ? today.plusDays(1) : today)
                    : stay.checkOut();
            List<LocalDate> toPost = stay.nights().stream()
                    .filter(night -> night.isBefore(firstUnused) && !booking.isNightPosted(night))
                    .toList();
            List<LocalDate> unused = stay.nights().stream().filter(night -> !night.isBefore(firstUnused)).toList();
            Money earlyDeparture = booking.plan().prepaid() ? booking.quote().totalFor(unused) : Money.ZERO;
            Money due = booking.folio().balance().plus(booking.quote().totalFor(toPost)).plus(earlyDeparture);
            String card = cardToken != null ? cardToken : booking.cardToken();

            if (due.isPositive()) { // never negative: a prepaid guest pays for unused nights too
                charge(booking, card, due);
            }
            // Paid: nothing below can fail for the guest any more.
            toPost.forEach(night -> booking.postNight(night, today));
            if (earlyDeparture.isPositive()) {
                booking.post(today, Folio.Kind.FEE, "Early departure, non-refundable nights", earlyDeparture);
            }
            if (due.isPositive()) {
                booking.post(today, Folio.Kind.PAYMENT, "Card payment", due.negate());
            }
            if (!unused.isEmpty()) {
                inventory(booking.stayType()).release(new DateRange(firstUnused, stay.checkOut()));
                booking.reschedule(booking.quote().endingOn(firstUnused));
            }
            if (booking.guaranteeId() != null) {
                release(booking.guaranteeId());
            }
            Room room = room(booking.roomNumber());
            room.vacate(bookingId);
            housekeeping.needsCleaning(room);
            booking.moveTo(BookingStatus.CHECKED_OUT);
            Receipt result = new Receipt(bookingId, room.number(), booking.folio().entries(),
                    due);
            booking.checkedOut(result);
            return result;
        });
    }

    // ---------------------------------------------------------------- night audit

    /**
     * Closes the business day: expires stale holds, posts every in-house night up to today that is not yet
     * posted, charges no-shows under their policy, relocates guests still waiting for a room, charges and flags
     * guests who stayed on past check-out, and extends repairs that are running late. Each booking is handled
     * under its own lock, and every step can be repeated safely, so a failed audit can simply run again.
     */
    public AuditReport runNightAudit() {
        audit.lock();
        try {
            LocalDate day = businessDate;
            int holdsExpired = expireHolds();
            retryPayments();
            int nights = 0;
            List<String> noShows = new ArrayList<>();
            List<String> relocated = new ArrayList<>();
            List<String> overstays = new ArrayList<>();
            List<String> failures = new ArrayList<>();
            for (Booking booking : bookings.values()) {
                try {
                    AuditStep step = booking.locked(() -> audit(booking, day));
                    nights += step.nights();
                    if (step.noShow()) {
                        noShows.add(booking.id());
                    }
                    if (step.relocated()) {
                        relocated.add(booking.id());
                    }
                    if (step.overstay()) {
                        overstays.add(booking.id());
                    }
                } catch (RuntimeException e) {
                    LOG.log(System.Logger.Level.WARNING, "Night audit could not process " + booking.id(), e);
                    failures.add(booking.id() + ": " + e.getMessage());
                }
            }
            int unconfirmed = unconfirmedPayments.size();
            if (unconfirmed > 0) {
                failures.add("Payments the provider has not confirmed: " + unconfirmed);
            }
            List<String> repairsExtended = extendLateRepairs(day.plusDays(1));
            businessDate = day.plusDays(1);
            return new AuditReport(day, nights, holdsExpired, noShows, relocated, overstays, repairsExtended, failures);
        } finally {
            audit.unlock();
        }
    }

    private AuditStep audit(Booking booking, LocalDate day) {
        DateRange stay = booking.stay();
        return switch (booking.status()) {
            case CHECKED_IN -> {
                boolean overstay = !day.isBefore(stay.checkOut());
                if (overstay) {
                    // Still here after the last booked night: the guest used tonight, so it is sold and charged.
                    DateRange tonight = new DateRange(stay.checkOut(), day.plusDays(1));
                    Quote extra = quote(booking.stayType(), tonight, booking.plan());
                    inventory(booking.stayType()).recordUse(tonight);
                    booking.reschedule(booking.quote().extendedBy(extra));
                }
                int posted = 0;
                for (LocalDate night : booking.stay().nights()) {
                    if (!night.isAfter(day) && booking.postNight(night, day)) {
                        posted++;
                    }
                }
                yield new AuditStep(posted, false, false, overstay);
            }
            case CONFIRMED -> {
                if (stay.checkIn().isAfter(day)) {
                    yield AuditStep.NOTHING;
                }
                if (position(waiting(booking.stayType()), booking.id()) > 0) {
                    relocate(booking); // they came, but no room freed up all night
                    yield new AuditStep(0, false, true, false);
                }
                Money penalty = booking.plan().cancellation().noShow().on(booking.quote());
                settlePenalty(booking, penalty, "No-show");
                inventory(booking.stayType()).release(stay);
                booking.moveTo(BookingStatus.NO_SHOW);
                yield new AuditStep(0, true, false, false);
            }
            default -> AuditStep.NOTHING;
        };
    }

    // ---------------------------------------------------------------- housekeeping and repairs

    /** Gives the attendant the most urgent dirty room, if any, and marks it as being cleaned. */
    public Optional<String> startCleaning(String attendant) {
        return housekeeping.startNext(attendant, urgencyByType()).map(Room::number);
    }

    /** Marks the room clean; the first guest waiting for its type gets it straight away. */
    public void finishCleaning(String roomNumber) {
        Room room = room(roomNumber);
        housekeeping.finish(room);
        offerToWaitingGuest(room);
    }

    /**
     * Takes an empty room out of service until {@code until}, or extends a repair already running. Returns the
     * nights on which the type is now sold beyond its rooms, which the staff is also alerted about.
     */
    public List<LocalDate> takeRoomOutOfOrder(String roomNumber, LocalDate until) {
        Room room = room(roomNumber);
        synchronized (maintenance) {
            LocalDate today = businessDate;
            if (!until.isAfter(today)) {
                throw new HotelException("A repair lasts at least until tomorrow");
            }
            LocalDate plannedUntil = outOfOrderUntil.get(roomNumber);
            DateRange nights;
            if (plannedUntil == null) {
                if (!room.takeOutOfOrder()) {
                    throw new HotelException("Room " + roomNumber + " can go out of order once it is empty and "
                            + "not being cleaned (it is " + room.status() + ")");
                }
                nights = new DateRange(today, until);
            } else if (until.isAfter(plannedUntil)) {
                nights = new DateRange(plannedUntil, until);
            } else {
                return List.of();
            }
            outOfOrderUntil.put(roomNumber, until);
            return removeFromSale(room, nights);
        }
    }

    public void returnRoomToService(String roomNumber) {
        Room room = room(roomNumber);
        synchronized (maintenance) {
            LocalDate plannedUntil = outOfOrderUntil.get(roomNumber);
            if (plannedUntil == null || !room.returnToService()) {
                throw new HotelException("Room " + roomNumber + " is not out of order");
            }
            outOfOrderUntil.remove(roomNumber);
            LocalDate today = businessDate;
            if (plannedUntil.isAfter(today)) {
                inventory(room.type()).returnToService(new DateRange(today, plannedUntil));
            }
            housekeeping.needsCleaning(room);
        }
    }

    // ---------------------------------------------------------------- queries

    public Booking booking(String bookingId) {
        Booking booking = bookings.get(bookingId);
        if (booking == null) {
            throw new HotelException("No booking " + bookingId);
        }
        return booking;
    }

    public Room room(String number) {
        Room room = rooms.get(number);
        if (room == null) {
            throw new HotelException("No room " + number);
        }
        return room;
    }

    public LocalDate businessDate() {
        return businessDate;
    }

    public int roomsLeft(String typeCode, DateRange stay) {
        return inventory(typeCode).available(stay);
    }

    public int sold(String typeCode, LocalDate night) {
        return inventory(typeCode).sold(night);
    }

    public List<Booking> bookings() {
        return bookings.values().stream().sorted(Comparator.comparing(Booking::id)).toList();
    }

    public List<String> cleaningQueue() {
        return housekeeping.queue();
    }

    public List<String> waitingFor(String typeCode) {
        Deque<String> queue = waiting(inventory(typeCode).type());
        synchronized (queue) {
            return List.copyOf(queue);
        }
    }

    // ---------------------------------------------------------------- internals

    private Booking open(String groupId, Guest guest, Quote quote, int guests, Set<Feature> preferences) {
        Booking booking = new Booking("B" + bookingNumbers.incrementAndGet(), groupId, guest, quote, guests,
                preferences, now().plus(settings.holdTime()));
        bookings.put(booking.id(), booking);
        return booking;
    }

    /**
     * Runs {@code action} once per idempotency key. A concurrent duplicate waits for the first attempt and
     * gets its result; a refusal is not remembered, so the same request may succeed later.
     */
    private List<Booking> once(String key, Object request, Supplier<List<Booking>> action) {
        Claim mine = new Claim(request, new CompletableFuture<>());
        Claim first = claims.putIfAbsent(key, mine);
        if (first != null) {
            if (!first.request().equals(request)) {
                throw new HotelException("Request " + key + " was already used for a different booking");
            }
            try {
                return first.result().join();
            } catch (CompletionException e) {
                throw e.getCause() instanceof RuntimeException cause ? cause : e;
            }
        }
        try {
            List<Booking> result = action.get();
            mine.result().complete(result);
            return result;
        } catch (RuntimeException e) {
            claims.remove(key, mine);
            mine.result().completeExceptionally(e);
            throw e;
        }
    }

    private String charge(Booking booking, String cardToken, Money amount) {
        return pay(booking, key -> payments.charge(key, cardToken, amount),
                (key, paymentId) -> payments.refund(key + "/undo", paymentId, amount));
    }

    private String authorize(Booking booking, String cardToken, Money amount) {
        return pay(booking, key -> payments.authorize(key, cardToken, amount),
                (key, authorizationId) -> payments.voidAuthorization(authorizationId));
    }

    /**
     * Makes a payment the guest is waiting for. Without an answer nobody knows whether the money moved, so the
     * attempt fails and is undone later: the same request with the same key tells what became of it, and
     * {@code undo} gives the money back. Every attempt has its own key, so the guest can try again at once.
     */
    private String pay(Booking booking, UnaryOperator<String> request, BiConsumer<String, String> undo) {
        String key = booking.nextPaymentKey();
        try {
            return request.apply(key);
        } catch (PaymentDeclinedException e) {
            throw e;
        } catch (RuntimeException e) {
            unconfirmedPayments.add(() -> {
                String id;
                try {
                    id = request.apply(key);
                } catch (PaymentDeclinedException declined) {
                    return; // no money moved
                }
                undo.accept(key, id);
            });
            throw e;
        }
    }

    private void release(String authorizationId) {
        send(() -> payments.voidAuthorization(authorizationId));
    }

    private void refund(Booking booking, Money amount) {
        send(() -> payments.refund(booking.id() + "/refund", booking.prepaymentId(), amount));
    }

    /** Sends a payment that follows from a decision already made. If it fails, {@link #retryPayments} repeats it. */
    private void send(Runnable payment) {
        if (!confirmed(payment)) {
            unconfirmedPayments.add(payment);
        }
    }

    private static boolean confirmed(Runnable payment) {
        try {
            payment.run();
            return true;
        } catch (RuntimeException e) {
            LOG.log(System.Logger.Level.WARNING, "Payment not confirmed, will retry: " + e);
            return false;
        }
    }

    /** A message that cannot be sent never undoes what it reports. */
    private void tell(Guest guest, String message) {
        try {
            notifier.toGuest(guest, message);
        } catch (RuntimeException e) {
            LOG.log(System.Logger.Level.WARNING, "Could not tell " + guest.name() + ": " + message, e);
        }
    }

    private void tellStaff(String message) {
        try {
            notifier.toStaff(message);
        } catch (RuntimeException e) {
            LOG.log(System.Logger.Level.WARNING, "Could not tell the staff: " + message, e);
        }
    }

    private Quote quote(RoomType type, DateRange stay, RatePlan plan) {
        RoomInventory inventory = inventory(type);
        return pricing.price(type, stay, plan, inventory::occupancy);
    }

    private void expire(Booking booking) {
        inventory(booking.stayType()).release(booking.stay());
        booking.moveTo(BookingStatus.EXPIRED);
    }

    private Cancellation cancelled(Booking booking, Cancellation cancellation) {
        booking.cancelled(cancellation);
        booking.moveTo(BookingStatus.CANCELLED);
        return cancellation;
    }

    /** Collects {@code penalty} from what the guest prepaid or guaranteed, gives back the rest; returns the refund. */
    private Money settlePenalty(Booking booking, Money penalty, String label) {
        LocalDate today = businessDate;
        if (booking.plan().prepaid()) {
            Money refund = booking.quote().total().minus(penalty);
            if (refund.isPositive()) {
                refund(booking, refund);
                booking.post(today, Folio.Kind.REFUND, "Refund", refund);
            }
            if (penalty.isPositive()) {
                booking.post(today, Folio.Kind.FEE, label, penalty);
            }
            return refund.isPositive() ? refund : Money.ZERO;
        }
        if (penalty.isPositive()) {
            String guarantee = booking.guaranteeId();
            send(() -> payments.capture(guarantee, penalty));
            booking.post(today, Folio.Kind.FEE, label, penalty);
            booking.post(today, Folio.Kind.PAYMENT, "Card payment", penalty.negate());
        } else {
            release(booking.guaranteeId());
        }
        return Money.ZERO;
    }

    private Optional<Room> assign(Booking booking, RoomType type) {
        List<Room> clean = rooms.values().stream()
                .filter(room -> room.type().equals(type) && room.status() == RoomStatus.VACANT_CLEAN)
                .toList();
        for (Room room : assigner.rank(clean, booking.preferences())) {
            if (room.occupy(booking.id())) {
                return Optional.of(room); // compare-and-set: another desk may have taken it a moment ago
            }
        }
        return Optional.empty();
    }

    /**
     * Upgrades only into a type with a spare physical room on every night of the stay; otherwise the upgrade
     * would just push one of that type's own guests out.
     */
    private Optional<CheckInResult> upgrade(Booking booking) {
        RoomType booked = booking.stayType();
        List<RoomType> better = inventories.values().stream()
                .map(RoomInventory::type)
                .filter(type -> type.rank() > booked.rank())
                .sorted(Comparator.comparingInt(RoomType::rank).thenComparing(RoomType::code))
                .toList();
        for (RoomType type : better) {
            RoomInventory inventory = inventory(type);
            if (!waiting(type).isEmpty() || !inventory.tryReservePhysical(booking.stay())) {
                continue;
            }
            Optional<Room> room = assign(booking, type);
            if (room.isEmpty()) {
                inventory.release(booking.stay());
                continue;
            }
            inventory(booked).release(booking.stay());
            booking.upgradeTo(type);
            return Optional.of(checkedIn(booking, room.get()));
        }
        return Optional.empty();
    }

    private CheckInResult checkedIn(Booking booking, Room room) {
        booking.checkedInto(room.number());
        booking.moveTo(BookingStatus.CHECKED_IN);
        return new CheckInResult.CheckedIn(room.number(), room.type(), booking.upgraded());
    }

    /** Rooms of the type a guest could still sleep in tonight: in service and not kept by a guest staying on. */
    private long roomsUsableTonight(RoomType type) {
        LocalDate today = businessDate;
        return rooms.values().stream()
                .filter(room -> room.type().equals(type) && room.status() != RoomStatus.OUT_OF_ORDER)
                .filter(room -> {
                    String occupant = room.occupant();
                    return occupant == null || !booking(occupant).stay().includesNight(today);
                })
                .count();
    }

    /** The hotel cannot house a confirmed guest: it pays for another hotel and gives back what was paid. */
    private CheckInResult relocate(Booking booking) {
        LocalDate today = businessDate;
        if (booking.plan().prepaid()) {
            Money total = booking.quote().total();
            refund(booking, total);
            booking.post(today, Folio.Kind.REFUND, "Refund, relocated to " + settings.partnerHotel(), total);
        } else {
            release(booking.guaranteeId());
        }
        inventory(booking.stayType()).release(booking.stay());
        leaveQueue(booking);
        booking.moveTo(BookingStatus.RELOCATED);
        tell(booking.guest(), "We are very sorry: we have no room for you tonight. We have booked you at "
                + settings.partnerHotel() + " at our expense, with transport there and back");
        tellStaff("Relocated booking " + booking.id() + " to " + settings.partnerHotel());
        return new CheckInResult.Relocated(settings.partnerHotel());
    }

    private void offerToWaitingGuest(Room room) {
        Deque<String> queue = waiting(room.type());
        while (true) {
            String bookingId;
            synchronized (queue) {
                bookingId = queue.peekFirst();
            }
            if (bookingId == null) {
                return;
            }
            Booking booking = booking(bookingId);
            Offered offered = booking.locked(() -> {
                if (booking.status() != BookingStatus.CONFIRMED) {
                    leaveQueue(booking);
                    return Offered.GONE;
                }
                if (!room.occupy(bookingId)) {
                    return Offered.ROOM_TAKEN;
                }
                leaveQueue(booking);
                checkedIn(booking, room);
                tell(booking.guest(), "Your room " + room.number()
                        + " is ready; please collect your key at the front desk");
                return Offered.HOUSED;
            });
            if (offered != Offered.GONE) {
                return;
            }
        }
    }

    private void leaveQueue(Booking booking) {
        Deque<String> queue = waiting(booking.stayType());
        synchronized (queue) {
            queue.remove(booking.id());
        }
    }

    /** 2 when a guest is waiting in the lobby for the type, 1 when today's arrivals outnumber its clean rooms. */
    private Map<String, Integer> urgencyByType() {
        LocalDate today = businessDate;
        Map<String, Integer> urgency = new HashMap<>();
        for (RoomInventory inventory : inventories.values()) {
            RoomType type = inventory.type();
            long arrivals = bookings.values().stream()
                    .filter(booking -> booking.status() == BookingStatus.CONFIRMED)
                    .filter(booking -> booking.stayType().equals(type) && booking.stay().checkIn().equals(today))
                    .count();
            long clean = rooms.values().stream()
                    .filter(room -> room.type().equals(type) && room.status() == RoomStatus.VACANT_CLEAN)
                    .count();
            urgency.put(type.code(), !waiting(type).isEmpty() ? 2 : arrivals > clean ? 1 : 0);
        }
        return urgency;
    }

    private List<String> extendLateRepairs(LocalDate nextDay) {
        synchronized (maintenance) {
            List<String> extended = new ArrayList<>();
            for (Map.Entry<String, LocalDate> repair : outOfOrderUntil.entrySet()) {
                if (!repair.getValue().isAfter(nextDay)) {
                    Room room = room(repair.getKey());
                    LocalDate until = nextDay.plusDays(1);
                    outOfOrderUntil.put(room.number(), until);
                    removeFromSale(room, new DateRange(repair.getValue(), until));
                    extended.add(room.number());
                }
            }
            return extended;
        }
    }

    private List<LocalDate> removeFromSale(Room room, DateRange nights) {
        List<LocalDate> oversold = inventory(room.type()).takeOutOfOrder(nights);
        if (!oversold.isEmpty()) {
            tellStaff(room.type().name() + " is sold beyond its rooms on " + oversold + " while room "
                    + room.number() + " is out of order");
        }
        return oversold;
    }

    private void validateStay(DateRange stay) {
        LocalDate today = businessDate;
        if (stay.checkIn().isBefore(today)) {
            throw new HotelException("Check-in cannot be in the past");
        }
        if (stay.nightCount() > settings.maxNights()) {
            throw new HotelException("Stays are limited to " + settings.maxNights() + " nights");
        }
        if (stay.checkIn().isAfter(today.plusDays(settings.bookingHorizonDays()))) {
            throw new HotelException("Bookings open " + settings.bookingHorizonDays() + " days ahead");
        }
    }

    private static void requireStatus(Booking booking, BookingStatus expected, String action) {
        if (booking.status() != expected) {
            throw new HotelException("Booking " + booking.id() + " is " + booking.status().label()
                    + " and cannot be " + action);
        }
    }

    private static int position(Deque<String> queue, String bookingId) {
        synchronized (queue) {
            int position = 1;
            for (String id : queue) {
                if (id.equals(bookingId)) {
                    return position;
                }
                position++;
            }
            return 0;
        }
    }

    /** The time is up, or the night audit has closed the first night in the meantime. */
    private boolean holdExpired(Booking booking) {
        return !now().isBefore(booking.holdExpiresAt()) || booking.stay().checkIn().isBefore(businessDate);
    }

    private Instant arrival(DateRange stay) {
        return stay.checkIn().atTime(settings.checkInTime()).atZone(settings.zone()).toInstant();
    }

    private Instant now() {
        return clock.instant();
    }

    private Deque<String> waiting(RoomType type) {
        return waiting.computeIfAbsent(type.code(), code -> new ConcurrentLinkedDeque<>());
    }

    private RoomInventory inventory(RoomType type) {
        return inventory(type.code());
    }

    private RoomInventory inventory(String typeCode) {
        RoomInventory inventory = inventories.get(typeCode);
        if (inventory == null) {
            throw new HotelException("No room type " + typeCode);
        }
        return inventory;
    }
}
