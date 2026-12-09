package com.lld.airline.flight;

import com.lld.airline.model.Cabin;

import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.OptionalInt;

/**
 * Seats sold in one cabin of one flight, by fare class. Callers hold the flight's lock.
 *
 * <p>Booking limits are nested: the top class may sell every authorized seat, and a sale in any class uses up the
 * limit of every class above it. So the cheapest class closes first, and a dearer class can always sell what a
 * cheaper one could.
 */
public final class CabinInventory {

    private final Cabin cabin;
    private final List<FareBucket> buckets;
    private final int[] sold;
    private int capacity;
    private int authorized;

    public CabinInventory(Cabin cabin, List<FareBucket> buckets, int capacity, int authorized) {
        this.cabin = cabin;
        this.buckets = List.copyOf(buckets);
        this.sold = new int[buckets.size()];
        this.capacity = capacity;
        this.authorized = authorized;
    }

    public Cabin cabin() {
        return cabin;
    }

    public List<FareBucket> buckets() {
        return buckets;
    }

    /** Physical seats. */
    public int capacity() {
        return capacity;
    }

    /** Seats that may be sold: the capacity plus any overbooking. */
    public int authorized() {
        return authorized;
    }

    public int sold() {
        return Arrays.stream(sold).sum();
    }

    public int sold(int index) {
        return sold[index];
    }

    /** Physical seats not yet sold; negative when the cabin is oversold. */
    public int unsold() {
        return capacity - sold();
    }

    public int indexOf(char code) {
        for (int i = 0; i < buckets.size(); i++) {
            if (buckets.get(i).code() == code) {
                return i;
            }
        }
        return -1;
    }

    /** The booking limit of a class: all authorized seats for the top class, its share of them for the others. */
    public int limit(int index) {
        return index == 0 ? authorized : authorized * buckets.get(index).limitPercent() / 100;
    }

    /** Seats class {@code index} can still sell: the tightest of its own limit and every limit above it. */
    public int available(int index, Instant now, Instant departure) {
        if (index < 0 || index >= buckets.size() || !buckets.get(index).onSale(now, departure)) {
            return 0;
        }
        int[] soldFrom = new int[buckets.size() + 1];
        for (int k = buckets.size() - 1; k >= 0; k--) {
            soldFrom[k] = soldFrom[k + 1] + sold[k];
        }
        int available = Integer.MAX_VALUE;
        for (int j = 0; j <= index; j++) {
            available = Math.min(available, limit(j) - soldFrom[j]);
        }
        return Math.max(0, available);
    }

    /** The cheapest class with room for {@code seats} seats, if any. */
    public OptionalInt cheapestOpen(int seats, Instant now, Instant departure) {
        for (int i = buckets.size() - 1; i >= 0; i--) {
            if (available(i, now, departure) >= seats) {
                return OptionalInt.of(i);
            }
        }
        return OptionalInt.empty();
    }

    public void sell(int index, int seats) {
        sold[index] += seats;
    }

    public void release(int index, int seats) {
        if (sold[index] < seats) {
            throw new IllegalStateException("Class " + buckets.get(index).code() + " has only " + sold[index] + " seats sold");
        }
        sold[index] -= seats;
    }

    void resize(int capacity, int authorized) {
        this.capacity = capacity;
        this.authorized = authorized;
    }
}
