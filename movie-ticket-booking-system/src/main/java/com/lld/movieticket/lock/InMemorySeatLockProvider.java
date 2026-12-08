package com.lld.movieticket.lock;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Per-seat locks in a {@link ConcurrentHashMap}; {@code compute} makes each check-and-set atomic.
 * Multi-seat requests lock seats in sorted order and roll back on the first conflict, which is the
 * same "acquire all or compensate" pattern used with Redis when a Lua script is not available.
 *
 * <p>Expired locks are treated as free the moment they expire (lazy expiry), so correctness never
 * depends on a cleanup job running on time.
 */
public final class InMemorySeatLockProvider implements SeatLockProvider {

    private record SeatKey(String showId, String seatId) {
    }

    private record SeatLock(String ownerId, Instant expiresAt) {
        boolean isActive(Instant now) {
            return now.isBefore(expiresAt);
        }
    }

    private final Map<SeatKey, SeatLock> locks = new ConcurrentHashMap<>();
    private final Clock clock;

    public InMemorySeatLockProvider(Clock clock) {
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    @Override
    public boolean tryLock(String showId, Collection<String> seatIds, String ownerId, Duration ttl) {
        Instant now = clock.instant();
        Instant expiresAt = now.plus(ttl);
        // Sorted order: two users asking for overlapping seats contend on the same first seat,
        // so one of them wins outright instead of both failing each other (livelock).
        List<String> ordered = seatIds.stream().distinct().sorted().toList();
        List<SeatKey> acquired = new ArrayList<>();
        for (String seatId : ordered) {
            SeatKey key = new SeatKey(showId, seatId);
            SeatLock result = locks.compute(key, (k, current) ->
                    current == null || !current.isActive(now) || current.ownerId().equals(ownerId)
                            ? new SeatLock(ownerId, expiresAt)
                            : current);
            if (!result.ownerId().equals(ownerId)) {
                acquired.forEach(k -> releaseIfOwner(k, ownerId)); // compensate: all-or-nothing
                return false;
            }
            acquired.add(key);
        }
        return true;
    }

    @Override
    public void unlock(String showId, Collection<String> seatIds, String ownerId) {
        seatIds.forEach(seatId -> releaseIfOwner(new SeatKey(showId, seatId), ownerId));
    }

    @Override
    public boolean isHeldBy(String showId, Collection<String> seatIds, String ownerId) {
        Instant now = clock.instant();
        return seatIds.stream().allMatch(seatId -> {
            SeatLock lock = locks.get(new SeatKey(showId, seatId));
            return lock != null && lock.ownerId().equals(ownerId) && lock.isActive(now);
        });
    }

    @Override
    public boolean isLocked(String showId, String seatId) {
        SeatLock lock = locks.get(new SeatKey(showId, seatId));
        return lock != null && lock.isActive(clock.instant());
    }

    @Override
    public int purgeExpired() {
        Instant now = clock.instant();
        int before = locks.size();
        // ConcurrentHashMap's removeIf removes an entry only if it still has the value we tested.
        locks.entrySet().removeIf(entry -> !entry.getValue().isActive(now));
        return Math.max(0, before - locks.size());
    }

    private void releaseIfOwner(SeatKey key, String ownerId) {
        locks.computeIfPresent(key, (k, lock) -> lock.ownerId().equals(ownerId) ? null : lock);
    }
}
