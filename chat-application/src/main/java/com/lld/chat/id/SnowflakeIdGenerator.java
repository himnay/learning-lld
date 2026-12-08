package com.lld.chat.id;

import java.time.Clock;
import java.time.Instant;
import java.util.Objects;

/**
 * 64-bit ids without coordination: 41 bits of milliseconds since {@link #EPOCH}, 10 bits of node id and
 * 12 bits of per-millisecond sequence. Unique per node, roughly time-ordered across nodes.
 *
 * <p>The generator never goes backwards: if the clock stands still past 4,096 ids in one millisecond, or an
 * NTP correction moves it back, it keeps counting on its last timestamp and borrows the next millisecond
 * instead of blocking or producing duplicates.
 */
public final class SnowflakeIdGenerator {

    public static final Instant EPOCH = Instant.parse("2026-01-01T00:00:00Z");

    private static final int NODE_BITS = 10;
    private static final int SEQUENCE_BITS = 12;
    private static final long MAX_NODE = (1L << NODE_BITS) - 1;
    private static final long SEQUENCE_MASK = (1L << SEQUENCE_BITS) - 1;

    private final long nodeId;
    private final Clock clock;
    private long lastTimestamp = -1;
    private long sequence;

    public SnowflakeIdGenerator(long nodeId, Clock clock) {
        if (nodeId < 0 || nodeId > MAX_NODE) {
            throw new IllegalArgumentException("nodeId must be between 0 and " + MAX_NODE);
        }
        this.nodeId = nodeId;
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    public synchronized long nextId() {
        long now = clock.millis() - EPOCH.toEpochMilli();
        if (now < 0) {
            throw new IllegalStateException("Clock is before the id epoch");
        }
        if (now > lastTimestamp) {
            lastTimestamp = now;
            sequence = 0;
        } else {
            sequence = (sequence + 1) & SEQUENCE_MASK;
            if (sequence == 0) {
                lastTimestamp++; // sequence exhausted for this millisecond: borrow the next one
            }
        }
        return (lastTimestamp << (NODE_BITS + SEQUENCE_BITS)) | (nodeId << SEQUENCE_BITS) | sequence;
    }

    public static Instant instantOf(long id) {
        return EPOCH.plusMillis(id >>> (NODE_BITS + SEQUENCE_BITS));
    }

    public static long nodeOf(long id) {
        return (id >>> SEQUENCE_BITS) & MAX_NODE;
    }
}
