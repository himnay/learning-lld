package com.lld.ridesharing.model;

/** Running average of 1 to 5 stars. Without ratings yet, a person shows as 5.0 (new). */
public final class Rating {

    private long stars;
    private int count;

    public static void requireValid(int stars) {
        if (stars < 1 || stars > 5) {
            throw new IllegalArgumentException("Ratings are 1 to 5 stars");
        }
    }

    public synchronized void add(int value) {
        requireValid(value);
        stars += value;
        count++;
    }

    public synchronized double average() {
        return count == 0 ? 5.0 : (double) stars / count;
    }

    public synchronized int count() {
        return count;
    }

    @Override
    public synchronized String toString() {
        return count == 0 ? "new" : String.format("%.2f (%d)", average(), count);
    }
}
