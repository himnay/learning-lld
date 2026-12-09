package com.lld.socialmedia.id;

import java.time.Clock;
import java.time.Instant;

/**
 * 64-bit ids that sort by creation time and need no coordination between servers: 41 bits of milliseconds since
 * 2026-01-01 (about 69 years), 10 bits of worker id (1,024 workers) and 12 bits of sequence (4,096 ids per millisecond
 * per worker). Feeds use them both as keys and as clocks: "every entry newer than id X" is a range scan.
 *
 * <p>Two clock problems are handled. When a millisecond's 4,096 ids run out, the generator borrows the next
 * millisecond instead of spinning until the clock moves. When the clock steps back (an NTP correction), ids carry on
 * from the last millisecond used, so they never repeat or go backwards; a step back of more than 5 seconds is refused,
 * because riding it out would stamp minutes of ids with the wrong time.
 */
public final class Snowflake {

    public static final Instant EPOCH = Instant.parse("2026-01-01T00:00:00Z");
    public static final int WORKER_BITS = 10;
    public static final int SEQUENCE_BITS = 12;
    public static final long MAX_WORKER = (1L << WORKER_BITS) - 1;
    public static final long MAX_SEQUENCE = (1L << SEQUENCE_BITS) - 1;
    public static final long TOLERATED_STEP_BACK_MS = 5_000;

    private final Clock clock;
    private final long worker;
    private long lastMillis = -1;
    private long sequence;

    public Snowflake(Clock clock, int workerId) {
        if (workerId < 0 || workerId > MAX_WORKER) {
            throw new IllegalArgumentException("A worker id is 0 to " + MAX_WORKER + ", not " + workerId);
        }
        this.clock = clock;
        this.worker = workerId;
    }

    public synchronized long next() {
        long now = clock.millis() - EPOCH.toEpochMilli();
        if (now < 0) {
            throw new IllegalStateException("The clock reads a time before the id epoch");
        }
        if (now < lastMillis) {
            if (lastMillis - now > TOLERATED_STEP_BACK_MS) {
                throw new IllegalStateException("The clock moved back " + (lastMillis - now) + " ms: no ids until it catches up");
            }
            now = lastMillis;
        }
        if (now == lastMillis) {
            sequence = (sequence + 1) & MAX_SEQUENCE;
            if (sequence == 0) {
                now = lastMillis + 1;
            }
        } else {
            sequence = 0;
        }
        lastMillis = now;
        return now << (WORKER_BITS + SEQUENCE_BITS) | worker << SEQUENCE_BITS | sequence;
    }

    public static Instant timeOf(long id) {
        return EPOCH.plusMillis(id >>> (WORKER_BITS + SEQUENCE_BITS));
    }

    public static int workerOf(long id) {
        return (int) (id >>> SEQUENCE_BITS & MAX_WORKER);
    }

    public static int sequenceOf(long id) {
        return (int) (id & MAX_SEQUENCE);
    }

    /** The smallest id any worker could make at {@code at}: "everything since then" is "every id from this one". */
    public static long firstIdAt(Instant at) {
        return (at.toEpochMilli() - EPOCH.toEpochMilli()) << (WORKER_BITS + SEQUENCE_BITS);
    }
}
