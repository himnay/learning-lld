package com.lld.filestorage.upload;

import com.lld.filestorage.chunk.ChunkHash;

import java.util.List;

/** The answer to "I want to save these chunks": the upload's id and the chunks the client must still send. */
public record UploadPlan(String sessionId, List<ChunkHash> missing) {

    public UploadPlan {
        missing = List.copyOf(missing);
    }
}
