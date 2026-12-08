package com.lld.movieticket.lock;

import java.time.Duration;
import java.util.Collection;

/**
 * Temporary seat holds with a time-to-live. In-memory here; in production the same contract is
 * implemented with Redis ({@code SET key owner NX PX ttl}) or a database row with an expiry column.
 */
public interface SeatLockProvider {

    /**
     * All-or-nothing: locks every seat for {@code ownerId}, or none. Re-locking seats the owner
     * already holds extends their TTL.
     */
    boolean tryLock(String showId, Collection<String> seatIds, String ownerId, Duration ttl);

    /** Releases only the seats still held by {@code ownerId}. */
    void unlock(String showId, Collection<String> seatIds, String ownerId);

    /** True if every seat is locked by {@code ownerId} and the lock has not expired. */
    boolean isHeldBy(String showId, Collection<String> seatIds, String ownerId);

    /** True if someone holds an unexpired lock on the seat. */
    boolean isLocked(String showId, String seatId);

    /** Drops expired entries so memory does not grow forever. */
    int purgeExpired();
}
