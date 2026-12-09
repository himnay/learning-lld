package com.lld.otp.limit;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Consecutive-failure lockout with exponential backoff: after {@code threshold} failures in a row the key is locked
 * for {@code base}, the next time for twice as long, and so on up to {@code max}. After {@code hardLimit} failures in
 * a row the key is barred: no lock expiry frees it, only a success recorded from elsewhere (a recovery code, support).
 * A success clears everything, and so does staying quiet and unlocked for {@code forgetAfter} ({@link #sweep}).
 * While locked, callers refuse without checking the code, so a locked attacker learns nothing.
 *
 * <p>Each state is immutable and replaced inside {@link ConcurrentHashMap#compute}, so concurrent failures are never
 * lost and a sweep never removes a state that changed after it looked.
 */
public final class Lockout {

    /** The rules: see the class comment. */
    public record Policy(int threshold, Duration base, Duration max, int hardLimit, Duration forgetAfter) {

        public Policy {
            if (threshold < 1 || hardLimit < threshold || base.isNegative() || max.compareTo(base) < 0) {
                throw new IllegalArgumentException("Lockout policy out of range");
            }
        }
    }

    private record State(int failures, int locks, int inARow, Instant until, Instant last) {
    }

    private final Clock clock;
    private final Policy policy;
    private final Map<String, State> states = new ConcurrentHashMap<>();

    public Lockout(Clock clock, Policy policy) {
        this.clock = clock;
        this.policy = policy;
    }

    /** How long {@code key} stays locked: zero if it is not locked. Check {@link #barred} first. */
    public Duration lockedFor(String key) {
        State state = states.get(key);
        Instant now = clock.instant();
        return state != null && now.isBefore(state.until()) ? Duration.between(now, state.until()) : Duration.ZERO;
    }

    /** Whether {@code key} reached the hard limit, and stays locked until {@link #succeed}. */
    public boolean barred(String key) {
        State state = states.get(key);
        return state != null && state.inARow() >= policy.hardLimit();
    }

    /** Records a failure. Returns the failures left before a lock: 0 when this one locked or barred the key. */
    public int fail(String key) {
        int[] left = new int[1];
        states.compute(key, (k, state) -> {
            Instant now = clock.instant();
            int failures = (state == null ? 0 : state.failures()) + 1;
            int locks = state == null ? 0 : state.locks();
            int inARow = (state == null ? 0 : state.inARow()) + 1;
            if (inARow >= policy.hardLimit()) {
                return new State(0, locks + 1, inARow, Instant.MAX, now);
            }
            if (failures < policy.threshold()) {
                left[0] = policy.threshold() - failures;
                return new State(failures, locks, inARow, state == null ? Instant.MIN : state.until(), now);
            }
            Duration lock = policy.base().multipliedBy(1L << Math.min(locks, 20));
            return new State(0, locks + 1, inARow, now.plus(lock.compareTo(policy.max()) > 0 ? policy.max() : lock), now);
        });
        return left[0];
    }

    public void succeed(String key) {
        states.remove(key);
    }

    /** Forgets keys unlocked and quiet for the policy's {@code forgetAfter}. Barred keys stay. Returns how many remain. */
    public int sweep() {
        Instant now = clock.instant();
        states.entrySet().removeIf(entry -> !now.isBefore(entry.getValue().until())
                && !now.isBefore(entry.getValue().last().plus(policy.forgetAfter())));
        return states.size();
    }
}
