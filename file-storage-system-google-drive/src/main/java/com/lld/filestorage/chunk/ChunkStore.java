package com.lld.filestorage.chunk;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;
import java.util.Set;

/**
 * Content-addressed chunk storage: each distinct chunk is kept once, however many files, versions and users use
 * it. A chunk counts references (one per use in a kept file version) and pins (one per open upload that relies
 * on it). Garbage collection deletes a chunk only when both are zero and it has been unused for the grace period,
 * so a download that already read a version's chunk list, or an upload told it need not send a chunk, never
 * finds the chunk gone.
 */
public final class ChunkStore {

    public record Stats(int chunks, long bytes) {
    }

    private static final class Stored {

        private final byte[] bytes;
        private int references;
        private int pins;
        private Instant unusedSince;

        private Stored(byte[] bytes, Instant now) {
            this.bytes = bytes;
            this.unusedSince = now;
        }

        private boolean inUse() {
            return references > 0 || pins > 0;
        }
    }

    private final Clock clock;
    private final Duration gracePeriod;
    private final Map<ChunkHash, Stored> chunks = new HashMap<>();
    private long bytes;

    public ChunkStore(Clock clock, Duration gracePeriod) {
        this.clock = clock;
        this.gracePeriod = gracePeriod;
    }

    /** Stores the bytes under their hash unless already stored, and pins the chunk for the caller's upload. */
    public synchronized ChunkHash storeAndPin(byte[] content) {
        ChunkHash hash = ChunkHash.of(content);
        Stored stored = chunks.get(hash);
        if (stored == null) {
            stored = new Stored(content.clone(), clock.instant());
            chunks.put(hash, stored);
            bytes += content.length;
        }
        stored.pins++;
        stored.unusedSince = null;
        return hash;
    }

    /** Pins a stored chunk for an upload that will use it; false if the chunk is not stored. */
    public synchronized boolean pin(ChunkHash hash) {
        Stored stored = chunks.get(hash);
        if (stored == null) {
            return false;
        }
        stored.pins++;
        stored.unusedSince = null;
        return true;
    }

    public synchronized void unpin(ChunkHash hash) {
        Stored stored = require(hash);
        if (stored.pins == 0) {
            throw new IllegalStateException("Chunk " + hash + " is not pinned");
        }
        stored.pins--;
        markIfUnused(stored);
    }

    public synchronized void addReference(ChunkHash hash) {
        Stored stored = require(hash);
        stored.references++;
        stored.unusedSince = null;
    }

    public synchronized void removeReference(ChunkHash hash) {
        Stored stored = require(hash);
        if (stored.references == 0) {
            throw new IllegalStateException("Chunk " + hash + " has no references");
        }
        stored.references--;
        markIfUnused(stored);
    }

    /** The chunk's bytes, checked against their address so silent corruption is caught instead of served. */
    public byte[] read(ChunkHash hash) {
        byte[] content;
        synchronized (this) {
            content = require(hash).bytes;
        }
        if (!ChunkHash.of(content).equals(hash)) {
            throw new IllegalStateException("Chunk " + hash + " is damaged");
        }
        return content.clone();
    }

    /** The size of a stored chunk, or -1 if it is not stored. */
    public synchronized int sizeOf(ChunkHash hash) {
        Stored stored = chunks.get(hash);
        return stored == null ? -1 : stored.bytes.length;
    }

    public synchronized boolean contains(ChunkHash hash) {
        return chunks.containsKey(hash);
    }

    public synchronized int references(ChunkHash hash) {
        Stored stored = chunks.get(hash);
        return stored == null ? 0 : stored.references;
    }

    public synchronized int pins(ChunkHash hash) {
        Stored stored = chunks.get(hash);
        return stored == null ? 0 : stored.pins;
    }

    public synchronized Set<ChunkHash> hashes() {
        return Set.copyOf(chunks.keySet());
    }

    public synchronized Stats stats() {
        return new Stats(chunks.size(), bytes);
    }

    /** Deletes chunks that nobody has used for the grace period; returns how many were deleted. */
    public synchronized int collectGarbage() {
        Instant cutoff = clock.instant().minus(gracePeriod);
        int deleted = 0;
        for (Iterator<Stored> it = chunks.values().iterator(); it.hasNext(); ) {
            Stored stored = it.next();
            if (!stored.inUse() && !stored.unusedSince.isAfter(cutoff)) {
                bytes -= stored.bytes.length;
                it.remove();
                deleted++;
            }
        }
        return deleted;
    }

    private Stored require(ChunkHash hash) {
        Stored stored = chunks.get(hash);
        if (stored == null) {
            throw new IllegalStateException("Chunk " + hash + " is missing");
        }
        return stored;
    }

    private void markIfUnused(Stored stored) {
        if (!stored.inUse()) {
            stored.unusedSince = clock.instant();
        }
    }
}
