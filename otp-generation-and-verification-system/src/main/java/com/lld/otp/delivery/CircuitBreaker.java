package com.lld.otp.delivery;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;

/**
 * Stops calling a provider that keeps failing. CLOSED: calls go through. After {@code threshold} failures in a row:
 * OPEN, calls are skipped (the next provider is tried at once instead of waiting on a dead one). After
 * {@code coolOff}: HALF_OPEN, one trial call is let through; its success closes the breaker, its failure opens it
 * again. A trial that never reports back (a hung call) is given up after another {@code coolOff}, so the breaker
 * cannot stay half-open for ever.
 */
public final class CircuitBreaker {

    public enum State { CLOSED, OPEN, HALF_OPEN }

    private final Clock clock;
    private final int threshold;
    private final Duration coolOff;
    private State state = State.CLOSED;
    private int failures;
    private Instant openedAt;
    private Instant trialStartedAt;

    public CircuitBreaker(Clock clock, int threshold, Duration coolOff) {
        this.clock = clock;
        this.threshold = threshold;
        this.coolOff = coolOff;
    }

    /** Whether a call may go through now. In HALF_OPEN only one caller gets the trial. */
    public synchronized boolean allow() {
        Instant now = clock.instant();
        if (state == State.OPEN && !now.isBefore(openedAt.plus(coolOff))) {
            state = State.HALF_OPEN;
            trialStartedAt = null;
        }
        return switch (state) {
            case CLOSED -> true;
            case OPEN -> false;
            case HALF_OPEN -> {
                if (trialStartedAt != null && now.isBefore(trialStartedAt.plus(coolOff))) {
                    yield false;
                }
                trialStartedAt = now;
                yield true;
            }
        };
    }

    /** Whether a call could go through now, without taking the trial. */
    public synchronized boolean available() {
        return state != State.OPEN || !clock.instant().isBefore(openedAt.plus(coolOff));
    }

    public synchronized void success() {
        state = State.CLOSED;
        failures = 0;
        trialStartedAt = null;
    }

    public synchronized void failure() {
        if (state == State.HALF_OPEN || ++failures >= threshold) {
            state = State.OPEN;
            openedAt = clock.instant();
            failures = 0;
            trialStartedAt = null;
        }
    }

    public synchronized State state() {
        return state;
    }
}
