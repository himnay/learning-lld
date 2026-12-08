package com.lld.filestorage.chunk;

import java.util.List;

/**
 * Splits content into chunks. Joining the chunks in order gives the content back; empty content has no chunks.
 * Chunking happens on the client: the server accepts any split whose chunks are within its size limit.
 */
public interface Chunker {

    List<byte[]> split(byte[] content);
}
