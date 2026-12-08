package com.lld.fooddelivery.model;

/** Running average of 1-5 star ratings. */
public final class Rating {

    private long count;
    private long stars;

    public synchronized void add(int value) {
        if (value < 1 || value > 5) {
            throw new IllegalArgumentException("Ratings are 1 to 5 stars");
        }
        count++;
        stars += value;
    }

    public synchronized double average() {
        return count == 0 ? 0 : (double) stars / count;
    }

    public synchronized long count() {
        return count;
    }
}
