package com.lld.socialmedia.feed;

import java.util.List;

/**
 * One page of a feed. A page can be shorter than asked for and still have more after it, when many entries were
 * hidden; only a null cursor means the end.
 */
public record FeedPage(List<FeedItem> items, String nextCursor) {

    public FeedPage {
        items = List.copyOf(items);
    }

    public boolean hasMore() {
        return nextCursor != null;
    }
}
