package com.lld.hotel.booking;

import com.lld.hotel.model.DateRange;
import com.lld.hotel.model.Feature;
import com.lld.hotel.model.Guest;
import com.lld.hotel.model.Money;
import com.lld.hotel.model.RoomType;
import com.lld.hotel.pricing.Quote;
import com.lld.hotel.pricing.RatePlan;

import java.time.Instant;
import java.time.LocalDate;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Supplier;

/**
 * One room for one stay. Guests book a room type; the physical room is chosen at check-in.
 *
 * <p>Every change happens under the booking's own lock, so a confirmation, a cancellation, the hold timer and
 * the night audit never interleave on one booking while different bookings proceed in parallel. Mutators
 * refuse to run without the lock. Fields are volatile so that reading them needs no lock.
 */
public final class Booking {

    private final String id;
    private final String groupId;
    private final Guest guest;
    private final RoomType bookedType;
    private final RatePlan plan;
    private final int guests;
    private final Set<Feature> preferences;
    private final Instant holdExpiresAt;
    private final ReentrantLock lock = new ReentrantLock();
    private final Folio folio = new Folio();
    private final Set<LocalDate> nightsPosted = new HashSet<>();

    private volatile BookingStatus status = BookingStatus.HELD;
    private volatile Quote quote;
    private volatile RoomType stayType;
    private volatile String roomNumber;
    private volatile String cardToken;
    private volatile String guaranteeId;
    private volatile Money guaranteeAmount = Money.ZERO;
    private volatile int guaranteeKeys;
    private volatile String prepaymentId;
    private volatile Cancellation cancellation;
    private volatile Receipt receipt;

    Booking(String id, String groupId, Guest guest, Quote quote, int guests, Set<Feature> preferences,
            Instant holdExpiresAt) {
        this.id = id;
        this.groupId = groupId;
        this.guest = guest;
        this.quote = quote;
        this.bookedType = quote.type();
        this.stayType = quote.type();
        this.plan = quote.plan();
        this.guests = guests;
        this.preferences = Set.copyOf(preferences);
        this.holdExpiresAt = holdExpiresAt;
    }

    public String id() {
        return id;
    }

    /** Set when the room was held together with others in one group request. */
    public String groupId() {
        return groupId;
    }

    public Guest guest() {
        return guest;
    }

    public BookingStatus status() {
        return status;
    }

    public DateRange stay() {
        return quote.stay();
    }

    public Quote quote() {
        return quote;
    }

    public RatePlan plan() {
        return plan;
    }

    public int guests() {
        return guests;
    }

    public Set<Feature> preferences() {
        return preferences;
    }

    public RoomType bookedType() {
        return bookedType;
    }

    /** The type whose inventory the booking holds: the booked type, or a better one after an upgrade. */
    public RoomType stayType() {
        return stayType;
    }

    public boolean upgraded() {
        return !stayType.equals(bookedType);
    }

    public String roomNumber() {
        return roomNumber;
    }

    public Instant holdExpiresAt() {
        return holdExpiresAt;
    }

    public String cardToken() {
        return cardToken;
    }

    public String guaranteeId() {
        return guaranteeId;
    }

    public Money guaranteeAmount() {
        return guaranteeAmount;
    }

    public String prepaymentId() {
        return prepaymentId;
    }

    public Folio folio() {
        return folio;
    }

    public Cancellation cancellation() {
        return cancellation;
    }

    public Receipt receipt() {
        return receipt;
    }

    public int nightsCharged() {
        return locked(nightsPosted::size);
    }

    <T> T locked(Supplier<T> action) {
        lock.lock();
        try {
            return action.get();
        } finally {
            lock.unlock();
        }
    }

    void moveTo(BookingStatus next) {
        requireLocked();
        if (!status.canMoveTo(next)) {
            throw new IllegalStateException("Booking " + id + " cannot go from " + status + " to " + next);
        }
        status = next;
    }

    /** The key for the confirmation's card hold: fixed, so retrying a confirmation never holds twice. */
    String firstGuaranteeKey() {
        return id + "/guarantee-1";
    }

    /** A fresh key for a replacement hold after a change of dates. */
    String nextGuaranteeKey() {
        requireLocked();
        guaranteeKeys = Math.max(guaranteeKeys, 1) + 1;
        return id + "/guarantee-" + guaranteeKeys;
    }

    void guaranteedBy(String authorizationId, Money amount, String card) {
        requireLocked();
        guaranteeId = authorizationId;
        guaranteeAmount = amount;
        cardToken = card;
    }

    void prepaidBy(String paymentId, String card) {
        requireLocked();
        prepaymentId = paymentId;
        cardToken = card;
    }

    /** New dates or a longer or shorter stay, with the prices for exactly those nights. */
    void reschedule(Quote newQuote) {
        requireLocked();
        quote = newQuote;
    }

    /** Moves the booking to a better type at the price already agreed. */
    void upgradeTo(RoomType type) {
        requireLocked();
        stayType = type;
        quote = quote.on(type);
    }

    void checkedInto(String room) {
        requireLocked();
        roomNumber = room;
    }

    /** Posts one night's room rate and tax, once: a second call for the same night does nothing. */
    boolean postNight(LocalDate night, LocalDate businessDate) {
        requireLocked();
        if (!nightsPosted.add(night)) {
            return false;
        }
        Quote.Night price = quote.night(night);
        folio.post(businessDate, Folio.Kind.ROOM, "Room " + roomNumber + ", night of " + night, price.rate());
        folio.post(businessDate, Folio.Kind.TAX, "Tax, night of " + night, price.tax());
        return true;
    }

    boolean isNightPosted(LocalDate night) {
        requireLocked();
        return nightsPosted.contains(night);
    }

    void post(LocalDate businessDate, Folio.Kind kind, String description, Money amount) {
        requireLocked();
        folio.post(businessDate, kind, description, amount);
    }

    void cancelled(Cancellation result) {
        requireLocked();
        cancellation = result;
    }

    void checkedOut(Receipt result) {
        requireLocked();
        receipt = result;
    }

    private void requireLocked() {
        if (!lock.isHeldByCurrentThread()) {
            throw new IllegalStateException("Booking " + id + " changed without holding its lock");
        }
    }

    @Override
    public String toString() {
        return "Booking[" + id + ", " + stayType.code() + ", " + stay() + ", " + status + "]";
    }
}
