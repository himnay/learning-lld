package com.lld.notification.resilience;

import java.time.Duration;
import java.util.Objects;
import java.util.concurrent.ThreadLocalRandom;
import java.util.random.RandomGenerator;

/**
 * base x 2^(attempt-1), capped. With full jitter the delay is uniform in [0, that value], which
 * spreads retries out so thousands of messages that failed together do not hit the recovering
 * provider at the same instant (thundering herd).
 */
public final class ExponentialBackoff implements BackoffPolicy {

    private final Duration base;
    private final Duration cap;
    private final boolean jitter;
    private final RandomGenerator random; // null: ThreadLocalRandom

    private ExponentialBackoff(Duration base, Duration cap, boolean jitter, RandomGenerator random) {
        this.base = Objects.requireNonNull(base, "base");
        this.cap = Objects.requireNonNull(cap, "cap");
        if (base.isNegative() || base.isZero() || cap.compareTo(base) < 0) {
            throw new IllegalArgumentException("Need 0 < base <= cap");
        }
        this.jitter = jitter;
        this.random = random;
    }

    public static ExponentialBackoff withoutJitter(Duration base, Duration cap) {
        return new ExponentialBackoff(base, cap, false, null);
    }

    public static ExponentialBackoff withFullJitter(Duration base, Duration cap) {
        return new ExponentialBackoff(base, cap, true, null);
    }

    /** Deterministic jitter for tests. */
    public static ExponentialBackoff withFullJitter(Duration base, Duration cap, RandomGenerator random) {
        return new ExponentialBackoff(base, cap, true, Objects.requireNonNull(random, "random"));
    }

    @Override
    public Duration delayFor(int attempt) {
        if (attempt < 1) {
            throw new IllegalArgumentException("attempt must be >= 1");
        }
        long baseMillis = base.toMillis();
        long capMillis = cap.toMillis();
        int shift = Math.min(attempt - 1, 30);
        long delay = baseMillis > (capMillis >> shift) ? capMillis : Math.min(capMillis, baseMillis << shift);
        if (!jitter) {
            return Duration.ofMillis(delay);
        }
        if (random == null) {
            return Duration.ofMillis(ThreadLocalRandom.current().nextLong(delay + 1));
        }
        synchronized (random) {
            return Duration.ofMillis(random.nextLong(delay + 1));
        }
    }
}
