package com.lld.hotel.model;

import java.util.EnumSet;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;

/**
 * A physical room. Its status and occupant change only by compare-and-set, so two front-desk agents checking
 * in two guests at the same moment can never hand out the same room.
 */
public final class Room {

    /** Status plus the booking in the room (only while occupied). */
    public record State(RoomStatus status, String bookingId) { }

    private final String number;
    private final int floor;
    private final RoomType type;
    private final Set<Feature> features;
    private final AtomicReference<State> state = new AtomicReference<>(new State(RoomStatus.VACANT_CLEAN, null));

    public Room(String number, int floor, RoomType type, Set<Feature> features) {
        this.number = number;
        this.floor = floor;
        this.type = type;
        this.features = features.isEmpty() ? EnumSet.noneOf(Feature.class) : EnumSet.copyOf(features);
    }

    public String number() {
        return number;
    }

    public int floor() {
        return floor;
    }

    public RoomType type() {
        return type;
    }

    public boolean has(Feature feature) {
        return features.contains(feature);
    }

    public Set<Feature> features() {
        return Set.copyOf(features);
    }

    public RoomStatus status() {
        return state.get().status();
    }

    public String occupant() {
        return state.get().bookingId();
    }

    public boolean occupy(String bookingId) {
        return move(RoomStatus.VACANT_CLEAN, null, new State(RoomStatus.OCCUPIED, bookingId));
    }

    public boolean vacate(String bookingId) {
        return move(RoomStatus.OCCUPIED, bookingId, new State(RoomStatus.VACANT_DIRTY, null));
    }

    public boolean startCleaning() {
        return move(RoomStatus.VACANT_DIRTY, null, new State(RoomStatus.CLEANING, null));
    }

    public boolean finishCleaning() {
        return move(RoomStatus.CLEANING, null, new State(RoomStatus.VACANT_CLEAN, null));
    }

    /** Only an empty room can go out of order. */
    public boolean takeOutOfOrder() {
        return move(RoomStatus.VACANT_CLEAN, null, new State(RoomStatus.OUT_OF_ORDER, null))
                || move(RoomStatus.VACANT_DIRTY, null, new State(RoomStatus.OUT_OF_ORDER, null));
    }

    /** Back from maintenance: needs cleaning before the next guest. */
    public boolean returnToService() {
        return move(RoomStatus.OUT_OF_ORDER, null, new State(RoomStatus.VACANT_DIRTY, null));
    }

    /**
     * Compare-and-set on the state's value. {@code AtomicReference} compares references, so the loop reads the
     * current object, checks its value, and swaps that exact object.
     */
    private boolean move(RoomStatus from, String bookingId, State to) {
        State current = state.get();
        while (current.status() == from && Objects.equals(current.bookingId(), bookingId)) {
            if (state.compareAndSet(current, to)) {
                return true;
            }
            current = state.get();
        }
        return false;
    }

    @Override
    public String toString() {
        return "Room " + number;
    }
}
