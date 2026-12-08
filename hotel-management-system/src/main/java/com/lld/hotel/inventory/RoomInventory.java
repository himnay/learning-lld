package com.lld.hotel.inventory;

import com.lld.hotel.model.DateRange;
import com.lld.hotel.model.RoomType;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Supplier;

/**
 * Nightly inventory of one room type: how many rooms are sold for each night. Guests book a type, not a room,
 * so a stay only needs one free unit on every one of its nights; the physical room is chosen at check-in.
 *
 * <p>Sellable rooms per night = physical rooms - rooms out of order that night + the overbooking allowance.
 * A stay is reserved all-or-nothing under the type's lock, so two guests can never both get the last room for
 * overlapping nights, while bookings of other types never wait for this lock.
 */
public final class RoomInventory {

    private final RoomType type;
    private final int overbookingPercent;
    private final Map<LocalDate, Integer> sold = new HashMap<>();
    private final Map<LocalDate, Integer> outOfOrder = new HashMap<>();
    private final ReentrantLock lock = new ReentrantLock();
    private int rooms;

    public RoomInventory(RoomType type, int overbookingPercent) {
        this.type = type;
        this.overbookingPercent = overbookingPercent;
    }

    public RoomType type() {
        return type;
    }

    public void addRoom() {
        locked(() -> rooms++);
    }

    /** Units still sellable on every night of the stay (the tightest night decides). */
    public int available(DateRange stay) {
        return locked(() -> Math.max(0,
                stay.nights().stream().mapToInt(night -> sellable(night) - soldOn(night)).min().orElse(0)));
    }

    /** Reserves one unit on every night of the stay, within the overbooking allowance; false if any night is full. */
    public boolean tryReserve(DateRange stay) {
        return locked(() -> reserveIfFree(stay, true));
    }

    /** Like {@link #tryReserve} but never beyond the physical rooms: for upgrades and extensions of in-house guests. */
    public boolean tryReservePhysical(DateRange stay) {
        return locked(() -> reserveIfFree(stay, false));
    }

    /**
     * Counts nights that were already used, whatever the limit: a guest who stayed on past check-out slept in a
     * room, so the night is sold even if that takes it beyond the rooms.
     */
    public void recordUse(DateRange nights) {
        locked(() -> {
            nights.nights().forEach(night -> sold.merge(night, 1, Integer::sum));
            return null;
        });
    }

    public void release(DateRange stay) {
        locked(() -> {
            stay.nights().forEach(night -> sold.merge(night, -1, Integer::sum));
            return null;
        });
    }

    /**
     * Moves a booking to new dates atomically: frees the old nights and takes the new ones, or keeps the old
     * nights if any new night is full. Nobody can grab the freed nights in between, because it all happens
     * under one lock.
     */
    public boolean move(DateRange from, DateRange to) {
        return locked(() -> {
            from.nights().forEach(night -> sold.merge(night, -1, Integer::sum));
            if (reserveIfFree(to, true)) {
                return true;
            }
            from.nights().forEach(night -> sold.merge(night, 1, Integer::sum));
            return false;
        });
    }

    /** Rooms sold for the night, including any sold beyond the physical rooms. */
    public int sold(LocalDate night) {
        return locked(() -> soldOn(night));
    }

    /** Sold rooms over physical rooms in service that night; above 1.0 when overbooked. */
    public double occupancy(LocalDate night) {
        return occupancyWithout(night, 0);
    }

    /**
     * Occupancy as if {@code ownUnits} of the night's sales did not exist: re-pricing a booking that already holds
     * the night must not charge it a demand surcharge it causes itself.
     */
    public double occupancyWithout(LocalDate night, int ownUnits) {
        return locked(() -> {
            int physical = rooms - outOfOrder.getOrDefault(night, 0);
            return physical <= 0 ? 1.0 : (double) (soldOn(night) - ownUnits) / physical;
        });
    }

    /** Takes one room out of the sellable count for the nights given; returns the nights now oversold. */
    public List<LocalDate> takeOutOfOrder(DateRange nights) {
        return locked(() -> {
            List<LocalDate> oversold = new ArrayList<>();
            for (LocalDate night : nights.nights()) {
                outOfOrder.merge(night, 1, Integer::sum);
                if (soldOn(night) > sellable(night)) {
                    oversold.add(night);
                }
            }
            return oversold;
        });
    }

    public void returnToService(DateRange nights) {
        locked(() -> {
            nights.nights().forEach(night -> outOfOrder.merge(night, -1, Integer::sum));
            return null;
        });
    }

    private boolean reserveIfFree(DateRange stay, boolean allowOverbooking) {
        for (LocalDate night : stay.nights()) {
            int limit = allowOverbooking ? sellable(night) : rooms - outOfOrder.getOrDefault(night, 0);
            if (soldOn(night) >= limit) {
                return false;
            }
        }
        stay.nights().forEach(night -> sold.merge(night, 1, Integer::sum));
        return true;
    }

    private int sellable(LocalDate night) {
        int physical = rooms - outOfOrder.getOrDefault(night, 0);
        return physical + physical * overbookingPercent / 100;
    }

    private int soldOn(LocalDate night) {
        return sold.getOrDefault(night, 0);
    }

    private <T> T locked(Supplier<T> action) {
        lock.lock();
        try {
            return action.get();
        } finally {
            lock.unlock();
        }
    }
}
