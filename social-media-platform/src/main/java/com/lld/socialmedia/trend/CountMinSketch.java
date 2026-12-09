package com.lld.socialmedia.trend;

/**
 * A Count-Min sketch: approximate counts for any number of distinct items in {@code width x depth} counters. Each item
 * maps to one counter per row; its estimate is the smallest of them. Collisions only add, so an estimate is never
 * below the true count, and with width w = ceil(e / epsilon) and depth d = ceil(ln(1 / delta)) it exceeds the true
 * count by more than epsilon x N (N = all additions) with probability at most delta.
 *
 * <p>Additions use the conservative update: only the counters at the current minimum are raised, since raising the
 * others would not change this item's estimate but would inflate the items they collide with.
 */
public final class CountMinSketch {

    private final int width;
    private final int depth;
    private final long[][] table;
    private long total;

    public CountMinSketch(int width, int depth) {
        if (width < 1 || depth < 1) {
            throw new IllegalArgumentException("A sketch needs at least one row and one column");
        }
        this.width = width;
        this.depth = depth;
        this.table = new long[depth][width];
    }

    public static CountMinSketch forError(double epsilon, double delta) {
        return new CountMinSketch((int) Math.ceil(Math.E / epsilon), (int) Math.ceil(Math.log(1 / delta)));
    }

    /** Adds one occurrence and returns the item's new estimate. */
    public long add(String item) {
        int[] slots = slots(item);
        long estimate = Long.MAX_VALUE;
        for (int row = 0; row < depth; row++) {
            estimate = Math.min(estimate, table[row][slots[row]]);
        }
        long raised = estimate + 1;
        for (int row = 0; row < depth; row++) {
            if (table[row][slots[row]] < raised) {
                table[row][slots[row]] = raised;
            }
        }
        total++;
        return raised;
    }

    public long estimate(String item) {
        int[] slots = slots(item);
        long estimate = Long.MAX_VALUE;
        for (int row = 0; row < depth; row++) {
            estimate = Math.min(estimate, table[row][slots[row]]);
        }
        return estimate;
    }

    /** All additions so far: the N in the error bound. */
    public long total() {
        return total;
    }

    public int width() {
        return width;
    }

    public int depth() {
        return depth;
    }

    private int[] slots(String item) {
        long first = Hashing.hash64(item);
        long second = Hashing.second(first);
        int[] slots = new int[depth];
        for (int row = 0; row < depth; row++) {
            slots[row] = Hashing.index(first, second, row, width);
        }
        return slots;
    }
}
