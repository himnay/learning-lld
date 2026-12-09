package com.lld.otp.limit;

import com.lld.otp.limit.SlidingWindowLimiter.Reservation;
import com.lld.otp.support.MutableClock;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;

class LimiterTest {

    private final MutableClock clock = new MutableClock(Instant.parse("2026-03-02T09:59:00Z"));

    @Test
    @DisplayName("A sliding window allows 5 events in any rolling hour: after 5 at 09:59, a sixth at 10:00 is refused for 59 minutes, where a fixed window would allow it")
    void noBurstAtTheBoundary() {
        // Given
        SlidingWindowLimiter limiter = new SlidingWindowLimiter(clock, 5, Duration.ofHours(1));
        for (int i = 0; i < 5; i++) {
            limiter.reserve("k");
        }
        clock.advance(Duration.ofMinutes(1));

        // When
        Reservation sixth = limiter.reserve("k");
        Reservation otherKey = limiter.reserve("other");

        // Then
        assertThat(sixth.granted()).isFalse();
        assertThat(sixth.retryAfter()).isEqualTo(Duration.ofMinutes(59));
        assertThat(otherKey.granted()).isTrue();
        clock.advance(Duration.ofMinutes(59));
        assertThat(limiter.reserve("k").granted()).isTrue();
    }

    @Test
    @DisplayName("A cancelled reservation gives its slot back, and cancelling a refusal changes nothing")
    void cancelledReservationsGiveTheSlotBack() {
        // Given
        SlidingWindowLimiter limiter = new SlidingWindowLimiter(clock, 1, Duration.ofHours(1));
        Reservation granted = limiter.reserve("k");
        Reservation refused = limiter.reserve("k");

        // When
        refused.cancelIfGranted();
        granted.cancelIfGranted();

        // Then
        assertThat(refused.granted()).isFalse();
        assertThat(limiter.used("k")).isZero();
        assertThat(limiter.reserve("k").granted()).isTrue();
    }

    @Test
    @DisplayName("Recording counts events past the limit, keeping only the newest, and a sweep forgets keys whose events have all aged out")
    void recordAndSweep() {
        // Given
        SlidingWindowLimiter limiter = new SlidingWindowLimiter(clock, 3, Duration.ofHours(1));
        for (int i = 0; i < 5; i++) {
            limiter.record("a");
            clock.advance(Duration.ofMinutes(10));
        }
        limiter.record("b");

        // When
        Duration wait = limiter.waitFor("a");
        int usedBefore = limiter.used("a");
        clock.advance(Duration.ofHours(1));
        int tracked = limiter.sweep();

        // Then
        assertThat(wait).isEqualTo(Duration.ofMinutes(30));
        assertThat(usedBefore).isEqualTo(3);
        assertThat(tracked).isZero();
        assertThat(limiter.waitFor("a")).isZero();
    }

    @Test
    @DisplayName("A lockout doubles each time up to its cap, a success clears it, and a quiet day forgets the escalation")
    void lockoutDoublesAndForgets() {
        // Given
        Lockout lockout = new Lockout(clock, new Lockout.Policy(2, Duration.ofMinutes(1), Duration.ofMinutes(3),
                Integer.MAX_VALUE, Duration.ofDays(1)));

        // When / Then
        assertThat(lockout.fail("k")).isEqualTo(1);
        assertThat(lockout.fail("k")).isZero();
        assertThat(lockout.lockedFor("k")).isEqualTo(Duration.ofMinutes(1));
        clock.advance(Duration.ofMinutes(1));
        assertThat(lockout.lockedFor("k")).isZero();
        failTwice(lockout);
        assertThat(lockout.lockedFor("k")).isEqualTo(Duration.ofMinutes(2));
        clock.advance(Duration.ofMinutes(2));
        failTwice(lockout);
        assertThat(lockout.lockedFor("k")).isEqualTo(Duration.ofMinutes(3));
        clock.advance(Duration.ofDays(1));
        assertThat(lockout.sweep()).isZero();
        failTwice(lockout);
        assertThat(lockout.lockedFor("k")).isEqualTo(Duration.ofMinutes(1));
        lockout.succeed("k");
        assertThat(lockout.lockedFor("k")).isZero();
    }

    @Test
    @DisplayName("At the hard limit of failures in a row a key is barred: no wait frees it and no sweep forgets it, only a success does")
    void hardLimitBarsUntilASuccess() {
        // Given
        Lockout lockout = new Lockout(clock, new Lockout.Policy(2, Duration.ofMinutes(1), Duration.ofMinutes(3), 5,
                Duration.ofDays(1)));
        failTwice(lockout);
        clock.advance(Duration.ofMinutes(1));
        failTwice(lockout);
        clock.advance(Duration.ofMinutes(2));

        // When
        int left = lockout.fail("k");
        clock.advance(Duration.ofDays(30));
        int remaining = lockout.sweep();

        // Then
        assertThat(left).isZero();
        assertThat(lockout.barred("k")).isTrue();
        assertThat(lockout.lockedFor("k")).isGreaterThan(Duration.ofDays(365));
        assertThat(remaining).isEqualTo(1);
        lockout.succeed("k");
        assertThat(lockout.barred("k")).isFalse();
        assertThat(lockout.lockedFor("k")).isZero();
    }

    private static void failTwice(Lockout lockout) {
        lockout.fail("k");
        lockout.fail("k");
    }
}
