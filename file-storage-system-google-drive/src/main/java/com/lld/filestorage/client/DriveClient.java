package com.lld.filestorage.client;

import com.lld.filestorage.chunk.ChunkHash;
import com.lld.filestorage.chunk.Chunker;
import com.lld.filestorage.drive.DriveService;
import com.lld.filestorage.upload.ChunkRef;
import com.lld.filestorage.upload.UploadPlan;
import com.lld.filestorage.upload.UploadResult;

import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;

/**
 * The device's half of the upload protocol: split the content into chunks, send their hashes, send only the chunks
 * the drive asks for, then commit. Counts the bytes it actually sent, which is what deduplication saves.
 */
public final class DriveClient {

    private final DriveService drive;
    private final Chunker chunker;
    private final String userId;
    private final AtomicLong bytesSent = new AtomicLong();

    public DriveClient(DriveService drive, Chunker chunker, String userId) {
        this.drive = drive;
        this.chunker = chunker;
        this.userId = userId;
    }

    public UploadResult upload(String folderId, String name, byte[] content) {
        List<byte[]> parts = chunker.split(content);
        return send(drive.startUpload(userId, folderId, name, refs(parts)), parts);
    }

    /** Saves new content for a file that this device last saw at {@code baseVersion}. */
    public UploadResult update(String fileId, int baseVersion, byte[] content) {
        List<byte[]> parts = chunker.split(content);
        return send(drive.startUpdate(userId, fileId, baseVersion, refs(parts)), parts);
    }

    public byte[] download(String fileId) {
        return drive.download(userId, fileId);
    }

    public long bytesSent() {
        return bytesSent.get();
    }

    private UploadResult send(UploadPlan plan, List<byte[]> parts) {
        Set<ChunkHash> missing = new HashSet<>(plan.missing());
        for (byte[] part : parts) {
            if (missing.remove(ChunkHash.of(part))) {
                drive.uploadChunk(userId, plan.sessionId(), part);
                bytesSent.addAndGet(part.length);
            }
        }
        return drive.commit(userId, plan.sessionId());
    }

    private static List<ChunkRef> refs(List<byte[]> parts) {
        return parts.stream().map(part -> new ChunkRef(ChunkHash.of(part), part.length)).toList();
    }
}
