package com.lld.socialmedia.trend;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * Trending hashtags: what is rising now, not what is always big. #monday is used by many people every Monday; a tag
 * used by 40 people this hour that is normally used by none is the trend.
 *
 * <p>Time is cut into buckets kept in a ring (window + baseline). Each bucket holds
 * <ul>
 *   <li>a {@link BloomFilter} of (user, tag) pairs, so each user counts once per tag per window, whatever they post;</li>
 *   <li>a {@link CountMinSketch} of tag counts, fixed in size however many distinct tags appear;</li>
 *   <li>its heaviest tags by estimate, as candidates: the sketch can estimate any tag, but cannot list them.</li>
 * </ul>
 * A slot is reset lazily when the ring comes back round to it. Ranking takes every candidate of the window and scores
 * velocity = (mentions + 5) / (expected + 5), where expected scales the baseline to the window's length. A tag must have
 * {@link TrendSettings#minMentions()} users and a velocity of at least {@link #MIN_VELOCITY}.
 *
 * <p>Events are placed by when they happened. One older than the ring is dropped and counted in {@link #dropped()};
 * one from the future (a skewed client clock) is placed in the current bucket.
 */
public final class TrendingService {

    public static final double SMOOTHING = 5;
    public static final double MIN_VELOCITY = 1.5;

    private static final class Bucket {
        long epoch = Long.MIN_VALUE;
        BloomFilter seen;
        CountMinSketch counts;
        final Map<String, Long> candidates = new HashMap<>();
    }

    private final Clock clock;
    private final TrendSettings settings;
    private final long bucketMillis;
    private final Bucket[] ring;
    private long dropped;

    public TrendingService(Clock clock, TrendSettings settings) {
        this.clock = clock;
        this.settings = settings;
        this.bucketMillis = settings.bucket().toMillis();
        this.ring = new Bucket[settings.windowBuckets() + settings.baselineBuckets()];
        for (int i = 0; i < ring.length; i++) {
            ring[i] = new Bucket();
        }
    }

    /** Counts {@code user}'s use of each tag at {@code at}. Returns how many tags counted (the rest were repeats). */
    public synchronized int record(String user, Collection<String> tags, Instant at) {
        long now = epochOf(clock.millis());
        long epoch = Math.min(epochOf(at.toEpochMilli()), now);
        if (epoch <= now - ring.length) {
            dropped++;
            return 0;
        }
        Bucket bucket = claim(epoch);
        int counted = 0;
        for (String tag : tags) {
            String pair = user + '\u0000' + tag;
            if (seenNear(pair, epoch, now)) {
                continue;
            }
            bucket.seen.add(pair);
            offer(bucket, tag, bucket.counts.add(tag));
            counted++;
        }
        return counted;
    }

    /** The top {@code k} rising tags, by velocity, then mentions, then name. */
    public synchronized List<Trend> trending(int k) {
        long now = epochOf(clock.millis());
        int window = settings.windowBuckets();
        int baseline = settings.baselineBuckets();
        Set<String> candidates = new TreeSet<>();
        for (long epoch = now - window + 1; epoch <= now; epoch++) {
            Bucket bucket = live(epoch);
            if (bucket != null) {
                candidates.addAll(bucket.candidates.keySet());
            }
        }
        List<Trend> trends = new ArrayList<>();
        for (String tag : candidates) {
            long mentions = sum(tag, now - window + 1, now);
            if (mentions < settings.minMentions()) {
                continue;
            }
            double expected = sum(tag, now - window - baseline + 1, now - window) * (double) window / baseline;
            double velocity = (mentions + SMOOTHING) / (expected + SMOOTHING);
            if (velocity >= MIN_VELOCITY) {
                trends.add(new Trend(tag, mentions, expected, velocity));
            }
        }
        trends.sort(Comparator.comparingDouble(Trend::velocity).reversed()
                .thenComparing(Comparator.comparingLong(Trend::mentions).reversed())
                .thenComparing(Trend::hashtag));
        return List.copyOf(trends.subList(0, Math.min(k, trends.size())));
    }

    /** Estimated users of {@code tag} in the current window. */
    public synchronized long mentions(String tag) {
        long now = epochOf(clock.millis());
        return sum(tag, now - settings.windowBuckets() + 1, now);
    }

    /** Events that arrived too late to place in any bucket. */
    public synchronized long dropped() {
        return dropped;
    }

    /** Whether any bucket in a window that contains {@code epoch} has seen the pair. */
    private boolean seenNear(String pair, long epoch, long now) {
        long last = Math.min(now, epoch + settings.windowBuckets() - 1);
        for (long e = epoch - settings.windowBuckets() + 1; e <= last; e++) {
            Bucket bucket = live(e);
            if (bucket != null && bucket.seen.mightContain(pair)) {
                return true;
            }
        }
        return false;
    }

    /** Keeps the bucket's heaviest tags; a newcomer replaces the lightest only if it is heavier. */
    private void offer(Bucket bucket, String tag, long estimate) {
        Map<String, Long> candidates = bucket.candidates;
        if (candidates.containsKey(tag) || candidates.size() < settings.candidates()) {
            candidates.put(tag, estimate);
            return;
        }
        Map.Entry<String, Long> lightest = candidates.entrySet().stream()
                .min(Map.Entry.<String, Long>comparingByValue()
                        .thenComparing(Map.Entry.<String, Long>comparingByKey().reversed()))
                .orElseThrow();
        if (estimate > lightest.getValue()) {
            candidates.remove(lightest.getKey());
            candidates.put(tag, estimate);
        }
    }

    private long sum(String tag, long from, long to) {
        long total = 0;
        for (long epoch = from; epoch <= to; epoch++) {
            Bucket bucket = live(epoch);
            if (bucket != null) {
                total += bucket.counts.estimate(tag);
            }
        }
        return total;
    }

    /** The bucket for {@code epoch}, reset first if its slot still holds an older one. */
    private Bucket claim(long epoch) {
        Bucket bucket = ring[(int) Math.floorMod(epoch, (long) ring.length)];
        if (bucket.epoch != epoch) {
            bucket.epoch = epoch;
            bucket.seen = BloomFilter.forCapacity(settings.expectedPerBucket(), settings.falsePositiveRate());
            bucket.counts = new CountMinSketch(settings.sketchWidth(), settings.sketchDepth());
            bucket.candidates.clear();
        }
        return bucket;
    }

    /** The bucket for {@code epoch} if its slot holds it, else null (never written, or since reused). */
    private Bucket live(long epoch) {
        Bucket bucket = ring[(int) Math.floorMod(epoch, (long) ring.length)];
        return bucket.epoch == epoch ? bucket : null;
    }

    private long epochOf(long millis) {
        return Math.floorDiv(millis, bucketMillis);
    }
}
