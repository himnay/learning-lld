package com.lld.filestorage.chunk;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.SplittableRandom;

/**
 * Content-defined chunking with a gear rolling hash, the idea behind FastCDC. A boundary falls after a byte where
 * the low bits of the hash are all zero. The low k bits of a gear hash depend only on the last k bytes, so a
 * boundary depends on the content just before it, not on its offset in the file. Inserting a byte changes only
 * the chunks around the edit; the boundaries after it fall in the same places, and those chunks deduplicate.
 * Minimum and maximum sizes bound every chunk.
 */
public final class ContentDefinedChunker implements Chunker {

    private static final long[] GEAR = new long[256];

    static {
        SplittableRandom random = new SplittableRandom(0x5EED_CDCL); // fixed: every client must cut in the same places
        for (int i = 0; i < GEAR.length; i++) {
            GEAR[i] = random.nextLong();
        }
    }

    private final int minSize;
    private final int maxSize;
    private final long mask;

    public ContentDefinedChunker(int minSize, int averageSize, int maxSize) {
        if (Integer.bitCount(averageSize) != 1) {
            throw new IllegalArgumentException("The average size must be a power of two");
        }
        if (minSize < 1 || minSize >= averageSize || averageSize >= maxSize) {
            throw new IllegalArgumentException("Sizes must satisfy 0 < min < average < max");
        }
        this.minSize = minSize;
        this.maxSize = maxSize;
        this.mask = averageSize - 1;
    }

    @Override
    public List<byte[]> split(byte[] content) {
        List<byte[]> chunks = new ArrayList<>();
        int start = 0;
        long hash = 0;
        for (int i = 0; i < content.length; i++) {
            hash = (hash << 1) + GEAR[content[i] & 0xFF];
            int length = i - start + 1;
            if (length >= maxSize || (length >= minSize && (hash & mask) == 0)) {
                chunks.add(Arrays.copyOfRange(content, start, i + 1));
                start = i + 1;
                hash = 0;
            }
        }
        if (start < content.length) {
            chunks.add(Arrays.copyOfRange(content, start, content.length));
        }
        return chunks;
    }
}
