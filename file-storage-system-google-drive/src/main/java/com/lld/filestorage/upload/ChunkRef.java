package com.lld.filestorage.upload;

import com.lld.filestorage.chunk.ChunkHash;

/** A chunk the client is about to save: its hash and size, sent before any bytes. */
public record ChunkRef(ChunkHash hash, int size) {

    public ChunkRef {
        if (size < 1) {
            throw new IllegalArgumentException("A chunk has at least one byte");
        }
    }
}
