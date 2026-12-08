package com.lld.filestorage.node;

import com.lld.filestorage.chunk.ChunkHash;

import java.time.Instant;
import java.util.List;

/**
 * One saved state of a file: the list of its chunks, in order. Versions share chunks, so keeping a version whose
 * content mostly matches the next one costs only the chunks that differ.
 */
public record FileVersion(int number, List<ChunkHash> chunks, long size, String authorId, Instant createdAt) {

    public FileVersion {
        chunks = List.copyOf(chunks);
    }

    public boolean sameContentAs(List<ChunkHash> other) {
        return chunks.equals(other);
    }
}
