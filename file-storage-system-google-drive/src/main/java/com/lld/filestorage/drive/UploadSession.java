package com.lld.filestorage.drive;

import com.lld.filestorage.StorageException;
import com.lld.filestorage.chunk.ChunkHash;
import com.lld.filestorage.upload.ChunkRef;
import com.lld.filestorage.upload.UploadResult;

import java.time.Instant;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * An upload in progress: the chunks declared, those the client still has to send, and those pinned in the chunk
 * store for it. Mutable; callers synchronise on the session.
 */
final class UploadSession {

    enum State { OPEN, COMMITTED, EXPIRED, CANCELLED }

    private final String id;
    private final String userId;
    private final String payerId;
    private final String folderId;
    private final String fileId;
    private final int baseVersion;
    private final String name;
    private final List<ChunkRef> chunks;
    private final Map<ChunkHash, Integer> sizes = new HashMap<>();
    private final long size;
    private final Instant expiresAt;
    private final Set<ChunkHash> pinned;
    private final Set<ChunkHash> missing;
    private State state = State.OPEN;
    private UploadResult result;

    UploadSession(String id, String userId, String payerId, String folderId, String fileId, int baseVersion,
                  String name, List<ChunkRef> chunks, long size, Set<ChunkHash> pinned, Set<ChunkHash> missing,
                  Instant expiresAt) {
        this.id = id;
        this.userId = userId;
        this.payerId = payerId;
        this.folderId = folderId;
        this.fileId = fileId;
        this.baseVersion = baseVersion;
        this.name = name;
        this.chunks = List.copyOf(chunks);
        this.size = size;
        this.pinned = new LinkedHashSet<>(pinned);
        this.missing = new LinkedHashSet<>(missing);
        this.expiresAt = expiresAt;
        chunks.forEach(ref -> sizes.put(ref.hash(), ref.size()));
    }

    String id() {
        return id;
    }

    String userId() {
        return userId;
    }

    /** Whose storage was reserved: the uploader for a new file, the file's owner for a new version. */
    String payerId() {
        return payerId;
    }

    String folderId() {
        return folderId;
    }

    String fileId() {
        return fileId;
    }

    int baseVersion() {
        return baseVersion;
    }

    String name() {
        return name;
    }

    long size() {
        return size;
    }

    Instant expiresAt() {
        return expiresAt;
    }

    State state() {
        return state;
    }

    UploadResult result() {
        return result;
    }

    boolean isUpdate() {
        return fileId != null;
    }

    List<ChunkHash> hashes() {
        return chunks.stream().map(ChunkRef::hash).toList();
    }

    List<ChunkHash> pinned() {
        return List.copyOf(pinned);
    }

    boolean isPinned(ChunkHash hash) {
        return pinned.contains(hash);
    }

    /** The chunks the client still has to send, in the order the file needs them. */
    List<ChunkHash> missing() {
        return List.copyOf(missing);
    }

    /** The size declared for the hash, or null if the upload does not include it. */
    Integer declaredSize(ChunkHash hash) {
        return sizes.get(hash);
    }

    void requireOpen(Instant now) {
        if (state == State.COMMITTED) {
            throw new StorageException("This upload is already finished");
        }
        if (state == State.CANCELLED) {
            throw new StorageException("This upload was cancelled");
        }
        if (state == State.EXPIRED || !now.isBefore(expiresAt)) {
            throw new StorageException("This upload has expired; please start again");
        }
    }

    void received(ChunkHash hash) {
        missing.remove(hash);
        pinned.add(hash);
    }

    void finish(UploadResult outcome) {
        state = State.COMMITTED;
        result = outcome;
    }

    /** Ends an upload that will not be committed: it expired or was cancelled. */
    void end(State end) {
        state = end;
    }
}
