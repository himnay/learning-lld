package com.lld.notification.resilience;

import java.time.Duration;
import java.time.Instant;

/**
 * {@code capacity} tokens refilled continuously over {@code period}. Exact integer arithmetic: one
 * token is stored as {@code periodNanos} units, so "2 per hour" refills exactly one token every
 * 30 minutes with no floating-point drift.
 */
public final class TokenBucket {

    private final long capacity;
    private final Duration period;
    private final long periodNanos;
    private long units;
    private Instant lastRefill;

    public TokenBucket(int capacity, Duration period, Instant now) {
        if (capacity < 1) {
            throw new IllegalArgumentException("capacity must be >= 1");
        }
        if (period.isZero() || period.isNegative()) {
            throw new IllegalArgumentException("period must be positive");
        }
        this.capacity = capacity;
        this.period = period;
        this.periodNanos = period.toNanos();
        this.units = Math.multiplyExact(this.capacity, periodNanos);
        this.lastRefill = now;
    }

    /** Takes a token and returns ZERO, or takes nothing and returns how long until a token is available. */
    public synchronized Duration tryAcquire(Instant now) {
        refill(now);
        if (units >= periodNanos) {
            units -= periodNanos;
            return Duration.ZERO;
        }
        return Duration.ofNanos(Math.ceilDiv(periodNanos - units, capacity));
    }

    private void refill(Instant now) {
        if (!now.isAfter(lastRefill)) {
            return; // same instant, or the clock went backwards
        }
        Duration gap = Duration.between(lastRefill, now);
        long elapsed = gap.compareTo(period) >= 0 ? periodNanos : gap.toNanos();
        units = Math.min(capacity * periodNanos, units + elapsed * capacity);
        lastRefill = now;
    }
}
