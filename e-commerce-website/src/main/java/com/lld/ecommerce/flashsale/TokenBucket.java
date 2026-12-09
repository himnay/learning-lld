package com.lld.ecommerce.flashsale;

import java.time.Duration;
import java.time.Instant;

/**
 * A rate limit: a burst of up to {@code capacity} attempts, then one more each {@code refillEvery}. It slows down
 * scripts that hammer the claim button without bothering a person who taps a few times.
 */
public final class TokenBucket {

    private final int capacity;
    private final Duration refillEvery;
    private int tokens;
    private Instant refilledAt;

    public TokenBucket(int capacity, Duration refillEvery, Instant now) {
        if (capacity <= 0 || refillEvery.isNegative() || refillEvery.isZero()) {
            throw new IllegalArgumentException("A bucket needs a positive capacity and refill time");
        }
        this.capacity = capacity;
        this.refillEvery = refillEvery;
        this.tokens = capacity;
        this.refilledAt = now;
    }

    /** Takes one token if there is one. */
    public synchronized boolean tryTake(Instant now) {
        long periods = Duration.between(refilledAt, now).toNanos() / refillEvery.toNanos();
        if (periods > 0) {
            tokens = (int) Math.min(capacity, tokens + periods);
            refilledAt = tokens == capacity ? now : refilledAt.plus(refillEvery.multipliedBy(periods));
        }
        if (tokens == 0) {
            return false;
        }
        tokens--;
        return true;
    }
}
