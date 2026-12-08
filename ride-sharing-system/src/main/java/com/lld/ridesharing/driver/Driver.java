package com.lld.ridesharing.driver;

import com.lld.ridesharing.geo.GeoPoint;
import com.lld.ridesharing.model.Rating;
import com.lld.ridesharing.model.Vehicle;

import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

/**
 * A driver. Status and ride change together by compare-and-set, so two rides can never both reserve the driver.
 * Location changes run one at a time under the driver's location lock (see {@link #whileLocating}), which
 * keeps the driver index in the same order as the pings.
 */
public final class Driver {

    /** Status and the ride it refers to, swapped as one value. */
    public record State(DriverStatus status, String rideId) {
    }

    private final String id;
    private final String name;
    private final Vehicle vehicle;
    private final Rating rating = new Rating();
    private final AtomicInteger cancellations = new AtomicInteger();
    private final AtomicReference<State> state = new AtomicReference<>(new State(DriverStatus.OFFLINE, null));
    private final Object locationLock = new Object();
    private volatile GeoPoint location;
    private volatile Instant lastSentAt;
    private volatile Instant lastHeardAt;

    public Driver(String id, String name, Vehicle vehicle) {
        this.id = id;
        this.name = name;
        this.vehicle = vehicle;
    }

    public boolean goOnline() {
        return move(DriverStatus.OFFLINE, null, new State(DriverStatus.AVAILABLE, null));
    }

    public boolean goOffline() {
        return move(DriverStatus.AVAILABLE, null, new State(DriverStatus.OFFLINE, null));
    }

    /** Holds the driver for one ride's offer. */
    public boolean reserve(String rideId) {
        return move(DriverStatus.AVAILABLE, null, new State(DriverStatus.OFFERED, rideId));
    }

    /** The offer was declined, missed or withdrawn. */
    public boolean release(String rideId) {
        return move(DriverStatus.OFFERED, rideId, new State(DriverStatus.AVAILABLE, null));
    }

    public boolean accept(String rideId) {
        return move(DriverStatus.OFFERED, rideId, new State(DriverStatus.EN_ROUTE, rideId));
    }

    public boolean startTrip(String rideId) {
        return move(DriverStatus.EN_ROUTE, rideId, new State(DriverStatus.ON_TRIP, rideId));
    }

    public boolean finishTrip(String rideId) {
        return move(DriverStatus.ON_TRIP, rideId, new State(DriverStatus.AVAILABLE, null));
    }

    /** The ride ended before pickup: cancelled by either side, or the rider did not show up. */
    public boolean leaveRide(String rideId) {
        return move(DriverStatus.EN_ROUTE, rideId, new State(DriverStatus.AVAILABLE, null));
    }

    /** Runs a location change; changes for one driver never overlap. */
    public <T> T whileLocating(Supplier<T> change) {
        synchronized (locationLock) {
            return change.get();
        }
    }

    /**
     * Records a ping. {@code sentAt} is the phone's clock and only orders this phone's pings; {@code heardAt} is
     * the server's clock and decides whether the driver is still there.
     */
    public void locate(GeoPoint point, Instant sentAt, Instant heardAt) {
        requireLocationLock();
        location = point;
        lastSentAt = sentAt;
        lastHeardAt = heardAt;
    }

    /** A position set by the server (going online), keeping the phone's ping order. */
    public void placeAt(GeoPoint point, Instant heardAt) {
        locate(point, lastSentAt, heardAt);
    }

    public boolean isFresh(Instant now, Duration staleAfter) {
        Instant heard = lastHeardAt;
        return heard != null && heard.isAfter(now.minus(staleAfter));
    }

    public void recordCancellation() {
        cancellations.incrementAndGet();
    }

    public String id() {
        return id;
    }

    public String name() {
        return name;
    }

    public Vehicle vehicle() {
        return vehicle;
    }

    public Rating rating() {
        return rating;
    }

    public int cancellations() {
        return cancellations.get();
    }

    public State state() {
        return state.get();
    }

    public DriverStatus status() {
        return state.get().status();
    }

    public GeoPoint location() {
        return location;
    }

    public Instant lastSentAt() {
        return lastSentAt;
    }

    private void requireLocationLock() {
        if (!Thread.holdsLock(locationLock)) {
            throw new IllegalStateException("Locations change only inside whileLocating");
        }
    }

    /** Compare-and-set on the value: swaps only if the current state still has this status and ride. */
    private boolean move(DriverStatus from, String rideId, State to) {
        State current = state.get();
        while (current.status() == from && Objects.equals(current.rideId(), rideId)) {
            if (state.compareAndSet(current, to)) {
                return true;
            }
            current = state.get();
        }
        return false;
    }

    @Override
    public String toString() {
        return name;
    }
}
