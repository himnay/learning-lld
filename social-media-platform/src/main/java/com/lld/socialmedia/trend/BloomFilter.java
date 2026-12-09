package com.lld.socialmedia.trend;

/**
 * A Bloom filter: a set that can answer "definitely not seen" or "probably seen" in a fixed number of bits. No false
 * negatives; false positives at a rate set by its size. Trending uses one per time bucket to count each user once per
 * hashtag: a false positive drops a genuine mention (a slight undercount), and nothing is ever counted twice.
 *
 * <p>For n items and a target false-positive rate p: m = -n ln p / (ln 2)^2 bits and k = (m / n) ln 2 hash functions.
 * At 1% that is about 9.6 bits per item, whatever the items' size.
 */
public final class BloomFilter {

    private final long[] words;
    private final int bits;
    private final int hashes;
    private int inserted;

    public BloomFilter(int bits, int hashes) {
        if (bits < 1 || hashes < 1) {
            throw new IllegalArgumentException("A Bloom filter needs at least one bit and one hash");
        }
        this.words = new long[(bits + 63) / 64];
        this.bits = bits;
        this.hashes = hashes;
    }

    public static BloomFilter forCapacity(int expected, double falsePositiveRate) {
        if (expected < 1 || falsePositiveRate <= 0 || falsePositiveRate >= 1) {
            throw new IllegalArgumentException("Need at least one item and a rate between 0 and 1");
        }
        double ln2 = Math.log(2);
        int bits = (int) Math.ceil(-expected * Math.log(falsePositiveRate) / (ln2 * ln2));
        int hashes = Math.max(1, (int) Math.round((double) bits / expected * ln2));
        return new BloomFilter(bits, hashes);
    }

    /** Adds the item. Returns true if it was certainly absent before (at least one of its bits was clear). */
    public boolean add(String item) {
        long first = Hashing.hash64(item);
        long second = Hashing.second(first);
        boolean changed = false;
        for (int i = 0; i < hashes; i++) {
            int bit = Hashing.index(first, second, i, bits);
            long mask = 1L << bit;
            int word = bit >>> 6;
            if ((words[word] & mask) == 0) {
                words[word] |= mask;
                changed = true;
            }
        }
        if (changed) {
            inserted++;
        }
        return changed;
    }

    public boolean mightContain(String item) {
        long first = Hashing.hash64(item);
        long second = Hashing.second(first);
        for (int i = 0; i < hashes; i++) {
            int bit = Hashing.index(first, second, i, bits);
            if ((words[bit >>> 6] & (1L << bit)) == 0) {
                return false;
            }
        }
        return true;
    }

    /** (1 - e^(-kn/m))^k for the n items added so far. */
    public double expectedFalsePositiveRate() {
        return Math.pow(1 - Math.exp(-(double) hashes * inserted / bits), hashes);
    }

    public int bits() {
        return bits;
    }

    public int hashes() {
        return hashes;
    }
}
