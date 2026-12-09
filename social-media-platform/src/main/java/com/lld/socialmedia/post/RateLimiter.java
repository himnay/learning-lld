package com.lld.socialmedia.post;

import java.time.Clock;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Per-user rate limit as a generic cell rate algorithm (GCRA). Each user has one number, the theoretical arrival time
 * (TAT): when their next post would be due if they posted at exactly the sustained rate. A post at time t is allowed
 * when {@code TAT - t <= (burst - 1) * interval}, and then moves TAT to {@code max(TAT, t) + interval}.
 *
 * <p>That is a token bucket of {@code burst} tokens refilled one per {@code interval}, stored as one long instead of a
 * count and a refill time, which is why a store such as Redis can apply it in one atomic update.
 */
final class RateLimiter {

    private final Clock clock;
    private final long interval;
    private final long tolerance;
    private final Map<String, Long> theoreticalArrival = new ConcurrentHashMap<>();

    RateLimiter(Clock clock, int burst, Duration every) {
        this.clock = clock;
        this.interval = every.toMillis();
        this.tolerance = (burst - 1) * interval;
    }

    /** Takes one post from {@code user}'s allowance: zero if allowed, otherwise how long until one is free. */
    Duration acquire(String user) {
        long now = clock.millis();
        long[] wait = {0};
        theoreticalArrival.compute(user, (key, tat) -> {
            long due = tat == null ? now : Math.max(tat, now);
            if (due - now > tolerance) {
                wait[0] = due - now - tolerance;
                return tat;
            }
            return due + interval;
        });
        return Duration.ofMillis(wait[0]);
    }
}
