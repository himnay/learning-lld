package com.lld.socialmedia.post;

import java.util.Set;

/**
 * Hears about committed changes to posts, synchronously and after every lock is released. The feed, trending and
 * notifications are listeners, so adding a consumer (search indexing, say) changes no posting code. A repost is
 * published like any post, and undoing it deletes it.
 */
public interface PostListener {

    default void published(Post post) {
    }

    /** {@code newlyMentioned}: handles the edit mentions that no earlier version did. */
    default void edited(Post post, Set<String> newlyMentioned) {
    }

    default void deleted(Post post) {
    }

    default void liked(String user, Post post) {
    }

    default void unliked(String user, Post post) {
    }
}
