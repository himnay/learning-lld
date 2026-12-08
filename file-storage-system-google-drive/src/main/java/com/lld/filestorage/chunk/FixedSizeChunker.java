package com.lld.filestorage.chunk;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Cuts every {@code size} bytes. Simple and fast, but inserting one byte near the start shifts every later
 * boundary, so no chunk after the edit matches the previous version any more.
 */
public final class FixedSizeChunker implements Chunker {

    private final int size;

    public FixedSizeChunker(int size) {
        if (size < 1) {
            throw new IllegalArgumentException("The chunk size must be positive");
        }
        this.size = size;
    }

    @Override
    public List<byte[]> split(byte[] content) {
        List<byte[]> chunks = new ArrayList<>();
        for (int start = 0; start < content.length; start += size) {
            chunks.add(Arrays.copyOfRange(content, start, Math.min(content.length, start + size)));
        }
        return chunks;
    }
}
