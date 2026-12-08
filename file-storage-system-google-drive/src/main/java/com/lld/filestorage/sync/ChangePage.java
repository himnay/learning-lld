package com.lld.filestorage.sync;

import java.util.List;

/** Changes after a cursor; pass {@code cursor} back to continue, and call again while {@code hasMore}. */
public record ChangePage(List<ChangeView> changes, long cursor, boolean hasMore) {

    public ChangePage {
        changes = List.copyOf(changes);
    }
}
