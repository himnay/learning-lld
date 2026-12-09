package com.lld.socialmedia;

import com.lld.socialmedia.id.Snowflake;
import com.lld.socialmedia.support.MutableClock;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class SnowflakeTest {

    private static final Instant START = Instant.parse("2026-03-02T09:00:00Z");

    private final MutableClock clock = new MutableClock(START);

    @Test
    @DisplayName("Ids made later sort higher and decode back to the time, worker and sequence they were made with")
    void idsSortByTimeAndDecode() {
        // Given
        Snowflake ids = new Snowflake(clock, 37);

        // When
        long first = ids.next();
        long second = ids.next();
        clock.advance(Duration.ofMillis(5));
        long third = ids.next();

        // Then
        assertThat(first).isLessThan(second);
        assertThat(second).isLessThan(third);
        assertThat(Snowflake.timeOf(first)).isEqualTo(START);
        assertThat(Snowflake.timeOf(third)).isEqualTo(START.plusMillis(5));
        assertThat(Snowflake.workerOf(third)).isEqualTo(37);
        assertThat(Snowflake.sequenceOf(first)).isZero();
        assertThat(Snowflake.sequenceOf(second)).isEqualTo(1);
        assertThat(Snowflake.sequenceOf(third)).isZero();
    }

    @Test
    @DisplayName("When one millisecond's 4,096 ids run out, the generator borrows the next millisecond instead of repeating an id")
    void sequenceOverflowBorrowsTheNextMillisecond() {
        // Given
        Snowflake ids = new Snowflake(clock, 1);
        List<Long> made = new ArrayList<>();

        // When
        for (int i = 0; i < 4_097; i++) {
            made.add(ids.next());
        }

        // Then
        assertThat(made).isSorted().doesNotHaveDuplicates();
        assertThat(new HashSet<>(made)).hasSize(4_097);
        long lastOfTheMillisecond = made.get(4_095);
        long borrowed = made.get(4_096);
        assertThat(Snowflake.timeOf(lastOfTheMillisecond)).isEqualTo(START);
        assertThat(Snowflake.sequenceOf(lastOfTheMillisecond)).isEqualTo(4_095);
        assertThat(Snowflake.timeOf(borrowed)).isEqualTo(START.plusMillis(1));
        assertThat(Snowflake.sequenceOf(borrowed)).isZero();
    }

    @Test
    @DisplayName("A clock that steps back a little is ridden out: ids keep growing from the last millisecond used")
    void aSmallClockStepBackIsRiddenOut() {
        // Given
        Snowflake ids = new Snowflake(clock, 1);
        clock.advance(Duration.ofSeconds(3));
        long before = ids.next();

        // When
        clock.advance(Duration.ofSeconds(-2));
        long after = ids.next();

        // Then
        assertThat(after).isGreaterThan(before);
        assertThat(Snowflake.timeOf(after)).isEqualTo(Snowflake.timeOf(before));
        assertThat(Snowflake.sequenceOf(after)).isEqualTo(1);
    }

    @Test
    @DisplayName("A clock that steps back more than five seconds stops id generation until the clock catches up")
    void aLargeClockStepBackIsRefused() {
        // Given
        Snowflake ids = new Snowflake(clock, 1);
        clock.advance(Duration.ofSeconds(10));
        long before = ids.next();

        // When
        clock.advance(Duration.ofSeconds(-6));

        // Then
        assertThatThrownBy(ids::next)
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("The clock moved back 6000 ms: no ids until it catches up");
        clock.advance(Duration.ofSeconds(6));
        assertThat(ids.next()).isGreaterThan(before);
    }

    @Test
    @DisplayName("Worker ids outside 0 to 1023 are refused, because they would spill into the time or sequence bits")
    void workerIdsAreRangeChecked() {
        // When / Then
        assertThatThrownBy(() -> new Snowflake(clock, 1_024))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("A worker id is 0 to 1023, not 1024");
        assertThatThrownBy(() -> new Snowflake(clock, -1)).hasMessage("A worker id is 0 to 1023, not -1");
        assertThat(Snowflake.workerOf(new Snowflake(clock, 1_023).next())).isEqualTo(1_023);
    }

    @Test
    @DisplayName("firstIdAt gives the smallest id any worker can make at an instant, so a range scan from it finds exactly what came after")
    void firstIdAtBoundsRangeScans() {
        // Given
        Snowflake low = new Snowflake(clock, 5);
        Snowflake high = new Snowflake(clock, 900);
        long early = high.next();
        clock.advance(Duration.ofMillis(1));
        Instant boundary = clock.instant();

        // When
        long fromLow = low.next();
        long fromHigh = high.next();
        long scanFrom = Snowflake.firstIdAt(boundary);

        // Then
        assertThat(early).isLessThan(scanFrom);
        assertThat(fromLow).isGreaterThanOrEqualTo(scanFrom);
        assertThat(fromHigh).isGreaterThanOrEqualTo(scanFrom);
        assertThat(Snowflake.timeOf(scanFrom)).isEqualTo(boundary);
    }
}
