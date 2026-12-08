package com.lld.ridesharing.ride;

import com.lld.ridesharing.driver.Driver;
import com.lld.ridesharing.geo.GeoPoint;
import com.lld.ridesharing.model.Money;
import com.lld.ridesharing.model.RideType;
import com.lld.ridesharing.model.Rider;
import com.lld.ridesharing.pricing.Quote;

import java.time.Duration;
import java.time.Instant;
import java.util.HashSet;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.DoubleAdder;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Supplier;

/**
 * One ride from request to completion. Everything that changes it runs under its lock (mutators check), so a
 * driver accepting, the offer timing out and the rider cancelling are applied one at a time, in some order.
 */
public final class Ride {

    private final String id;
    private final Rider rider;
    private final Quote quote;
    private final String pickupPin;
    private final Instant requestedAt;
    private final String authorizationId;
    private final ReentrantLock lock = new ReentrantLock();
    private final Set<String> passedOver = new HashSet<>();
    private final DoubleAdder kmDriven = new DoubleAdder();
    private final AtomicBoolean ratedByRider = new AtomicBoolean();
    private final AtomicBoolean ratedByDriver = new AtomicBoolean();

    private volatile RideStatus status = RideStatus.MATCHING;
    private volatile Instant matchingDeadline;
    private volatile Offer offer;
    private volatile int offersSent;
    private volatile Driver driver;
    private volatile Instant acceptedAt;
    private volatile Instant pickupDueBy;
    private volatile Instant arrivedAt;
    private volatile Instant startedAt;
    private volatile GeoPoint trackedTo;
    private volatile Instant trackedAt;
    private volatile Receipt receipt;
    private volatile Cancellation cancellation;

    Ride(String id, Rider rider, Quote quote, String pickupPin, Instant requestedAt, String authorizationId,
         Instant matchingDeadline) {
        this.id = id;
        this.rider = rider;
        this.quote = quote;
        this.pickupPin = pickupPin;
        this.requestedAt = requestedAt;
        this.authorizationId = authorizationId;
        this.matchingDeadline = matchingDeadline;
    }

    <T> T locked(Supplier<T> action) {
        lock.lock();
        try {
            return action.get();
        } finally {
            lock.unlock();
        }
    }

    void offerTo(Offer next) {
        requireLocked();
        if (status != RideStatus.MATCHING || offer != null) {
            throw new IllegalStateException("Ride " + id + " cannot be offered now");
        }
        offer = next;
        offersSent++;
    }

    /** Ends the open offer without a match; that driver is not asked again for this ride. */
    Offer endOffer() {
        requireLocked();
        Offer ended = offer;
        offer = null;
        passedOver.add(ended.driverId());
        return ended;
    }

    void assign(Driver accepted, Instant at, Duration pickupEta) {
        moveTo(RideStatus.ACCEPTED);
        offer = null;
        driver = accepted;
        acceptedAt = at;
        pickupDueBy = at.plus(pickupEta);
    }

    /** The driver cancelled before pickup: look again, never asking that driver. */
    void rematch(Instant deadline) {
        moveTo(RideStatus.MATCHING);
        passedOver.add(driver.id());
        driver = null;
        acceptedAt = null;
        pickupDueBy = null;
        arrivedAt = null;
        matchingDeadline = deadline;
    }

    void arrive(Instant at) {
        moveTo(RideStatus.ARRIVED);
        arrivedAt = at;
    }

    /** Starts the trip; the GPS distance is measured from {@code from}, the driver's last position. */
    void start(Instant at, GeoPoint from, Instant fromSentAt) {
        moveTo(RideStatus.IN_PROGRESS);
        startedAt = at;
        trackedTo = from;
        trackedAt = fromSentAt;
    }

    void complete(Receipt bill) {
        moveTo(RideStatus.COMPLETED);
        receipt = bill;
    }

    void cancel(Cancellation how) {
        moveTo(RideStatus.CANCELLED);
        offer = null;
        cancellation = how;
    }

    void unmatched() {
        moveTo(RideStatus.UNMATCHED);
    }

    /**
     * Adds the way from the last good GPS point to this one. A jump faster than {@code maxKmh} is a GPS error:
     * it is skipped and the last good point kept, so the next sensible ping continues from there. Only the
     * trip's driver calls this, one ping at a time, using the phone's clock.
     */
    void track(GeoPoint to, Instant sentAt, double maxKmh) {
        GeoPoint from = trackedTo;
        Instant fromAt = trackedAt;
        if (from == null) {
            return;
        }
        double km = from.distanceKm(to);
        if (fromAt != null) {
            double hours = Duration.between(fromAt, sentAt).toMillis() / 3_600_000.0;
            if (hours <= 0 || km / hours > maxKmh) {
                return;
            }
        }
        kmDriven.add(km);
        trackedTo = to;
        trackedAt = sentAt;
    }

    /** The last GPS point that passed the jump filter: where the trip really is. */
    GeoPoint lastTrackedPoint() {
        return trackedTo;
    }

    boolean markRatedByRider() {
        return ratedByRider.compareAndSet(false, true);
    }

    boolean markRatedByDriver() {
        return ratedByDriver.compareAndSet(false, true);
    }

    public String id() {
        return id;
    }

    public Rider rider() {
        return rider;
    }

    public Quote quote() {
        return quote;
    }

    public RideType type() {
        return quote.type();
    }

    public GeoPoint pickup() {
        return quote.pickup();
    }

    public Money upfrontPrice() {
        return quote.fare();
    }

    /** Shown to the rider only; the driver needs it from the rider to start the trip. */
    public String pickupPin() {
        return pickupPin;
    }

    public Instant requestedAt() {
        return requestedAt;
    }

    public String authorizationId() {
        return authorizationId;
    }

    public RideStatus status() {
        return status;
    }

    public Instant matchingDeadline() {
        return matchingDeadline;
    }

    public Optional<Offer> pendingOffer() {
        return Optional.ofNullable(offer);
    }

    public int offersSent() {
        return offersSent;
    }

    public Optional<Driver> driver() {
        return Optional.ofNullable(driver);
    }

    public Instant acceptedAt() {
        return acceptedAt;
    }

    public Instant pickupDueBy() {
        return pickupDueBy;
    }

    public Instant arrivedAt() {
        return arrivedAt;
    }

    public Instant startedAt() {
        return startedAt;
    }

    public double kmDriven() {
        return kmDriven.sum();
    }

    public Optional<Receipt> receipt() {
        return Optional.ofNullable(receipt);
    }

    public Optional<Cancellation> cancellation() {
        return Optional.ofNullable(cancellation);
    }

    /** Drivers who declined, missed the offer or cancelled; read under the lock for a consistent copy. */
    public Set<String> passedOver() {
        return locked(() -> Set.copyOf(passedOver));
    }

    Set<String> passedOverLocked() {
        requireLocked();
        return passedOver;
    }

    private void moveTo(RideStatus next) {
        requireLocked();
        if (!status.canMoveTo(next)) {
            throw new IllegalStateException("Ride " + id + " cannot go from " + status + " to " + next);
        }
        status = next;
    }

    private void requireLocked() {
        if (!lock.isHeldByCurrentThread()) {
            throw new IllegalStateException("Ride " + id + " must be locked");
        }
    }

    @Override
    public String toString() {
        return id + " (" + status.label() + ")";
    }
}
