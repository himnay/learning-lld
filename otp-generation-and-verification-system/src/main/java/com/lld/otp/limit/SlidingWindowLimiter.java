package com.lld.otp.limit;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * At most {@code limit} events per key in any rolling {@code window}: an exact sliding log of timestamps, at most
 * {@code limit} per key. A fixed window would allow twice the limit across a boundary (5 at 09:59, 5 more at 10:00).
 *
 * <p>Every read and change of a key's log runs inside {@link ConcurrentHashMap#compute}, so it is atomic without a
 * lock of its own, the time is read inside it (so logs stay in order), and a log left empty is removed in the same
 * step. {@link #sweep} drops logs whose events have all aged out, so idle keys cost no memory.
 *
 * <p>A send must pass several limits at once (the number, the network, the country). {@link #reserve} returns a
 * {@link Reservation} that can be cancelled, so a send refused by a later limit gives back what earlier limits granted.
 */
public final class SlidingWindowLimiter {

    /** A granted slot ({@code granted}), or a refusal saying how long until a slot frees up. */
    public record Reservation(boolean granted, Duration retryAfter, Runnable cancel) {

        public void cancelIfGranted() {
            if (granted) {
                cancel.run();
            }
        }
    }

    private final Clock clock;
    private final int limit;
    private final Duration window;
    private final Map<String, Deque<Instant>> logs = new ConcurrentHashMap<>();

    public SlidingWindowLimiter(Clock clock, int limit, Duration window) {
        if (limit < 1) {
            throw new IllegalArgumentException("A limit allows at least one event");
        }
        this.clock = clock;
        this.limit = limit;
        this.window = window;
    }

    /** Takes a slot for {@code key} if one is free. */
    public Reservation reserve(String key) {
        Instant[] taken = new Instant[1];
        Duration[] wait = new Duration[1];
        logs.compute(key, (k, log) -> {
            Deque<Instant> events = log == null ? new ArrayDeque<>() : log;
            Instant now = clock.instant();
            prune(events, now);
            if (events.size() >= limit) {
                wait[0] = Duration.between(now, events.peekFirst().plus(window));
            } else {
                events.addLast(now);
                taken[0] = now;
            }
            return events.isEmpty() ? null : events;
        });
        if (taken[0] == null) {
            return new Reservation(false, wait[0], () -> { });
        }
        return new Reservation(true, Duration.ZERO, () -> logs.computeIfPresent(key, (k, log) -> {
            log.removeLastOccurrence(taken[0]);
            return log.isEmpty() ? null : log;
        }));
    }

    /** How long until {@code key} has a free slot: zero if it has one now. Takes nothing. */
    public Duration waitFor(String key) {
        Duration[] wait = {Duration.ZERO};
        logs.computeIfPresent(key, (k, log) -> {
            Instant now = clock.instant();
            prune(log, now);
            if (log.size() >= limit) {
                wait[0] = Duration.between(now, log.peekFirst().plus(window));
            }
            return log.isEmpty() ? null : log;
        });
        return wait[0];
    }

    /** Records an event whether or not the limit is reached, such as a failed attempt. */
    public void record(String key) {
        logs.compute(key, (k, log) -> {
            Deque<Instant> events = log == null ? new ArrayDeque<>() : log;
            Instant now = clock.instant();
            prune(events, now);
            events.addLast(now);
            while (events.size() > limit) {
                events.pollFirst();
            }
            return events;
        });
    }

    /** Events for {@code key} in the current window. */
    public int used(String key) {
        int[] used = {0};
        logs.computeIfPresent(key, (k, log) -> {
            prune(log, clock.instant());
            used[0] = log.size();
            return log.isEmpty() ? null : log;
        });
        return used[0];
    }

    /** Drops logs whose events have all aged out. Returns how many keys are still tracked. */
    public int sweep() {
        for (String key : logs.keySet()) {
            logs.computeIfPresent(key, (k, log) -> {
                prune(log, clock.instant());
                return log.isEmpty() ? null : log;
            });
        }
        return logs.size();
    }

    private void prune(Deque<Instant> log, Instant now) {
        Instant oldest = now.minus(window);
        while (!log.isEmpty() && !log.peekFirst().isAfter(oldest)) {
            log.pollFirst();
        }
    }
}
