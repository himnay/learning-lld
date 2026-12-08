package com.lld.filestorage.sync;

/** A change as one person's device sees it. {@code visible} false means: remove the item from this device. */
public record ChangeView(long sequence, String nodeId, ChangeKind kind, boolean visible) {
}
