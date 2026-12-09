package com.lld.socialmedia.trend;

import java.time.Duration;

/**
 * Trending's tunables.
 *
 * @param bucket            length of one time bucket
 * @param windowBuckets     buckets in the window that is ranked (12 x 5 min = the last hour)
 * @param baselineBuckets   buckets before the window that say what is normal (72 x 5 min = the 6 hours before)
 * @param minMentions       users who must use a tag in the window before it can trend
 * @param sketchWidth       Count-Min columns per bucket
 * @param sketchDepth       Count-Min rows per bucket
 * @param candidates        tags each bucket keeps as candidates (its heaviest by estimate)
 * @param expectedPerBucket distinct (user, tag) pairs one bucket's Bloom filter is sized for
 * @param falsePositiveRate the Bloom filter's target rate at that size
 */
public record TrendSettings(Duration bucket, int windowBuckets, int baselineBuckets, int minMentions, int sketchWidth,
                            int sketchDepth, int candidates, int expectedPerBucket, double falsePositiveRate) {

    public TrendSettings {
        if (bucket.isNegative() || bucket.isZero() || windowBuckets < 1 || baselineBuckets < 1 || minMentions < 1
                || candidates < 1) {
            throw new IllegalArgumentException("Trend settings out of range");
        }
    }

    public static TrendSettings defaults() {
        return new TrendSettings(Duration.ofMinutes(5), 12, 72, 10, 2048, 4, 100, 10_000, 0.01);
    }

    public TrendSettings withMinMentions(int users) {
        return new TrendSettings(bucket, windowBuckets, baselineBuckets, users, sketchWidth, sketchDepth, candidates,
                expectedPerBucket, falsePositiveRate);
    }
}
