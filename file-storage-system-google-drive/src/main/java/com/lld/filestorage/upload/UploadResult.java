package com.lld.filestorage.upload;

/** What a committed upload became. */
public record UploadResult(String fileId, String name, int version, Outcome outcome) {

    public enum Outcome {
        /** A new file. */
        CREATED,
        /** A new version of an existing file. */
        NEW_VERSION,
        /** The content was the same as the current version: nothing was saved. */
        UNCHANGED,
        /** The file changed since this edit began, so the edit was saved beside it as a conflicted copy. */
        CONFLICTED_COPY
    }
}
