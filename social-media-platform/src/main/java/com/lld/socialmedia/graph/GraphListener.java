package com.lld.socialmedia.graph;

/**
 * Hears about changes to the graph after they are committed and every lock is released, so a listener may call back
 * into the graph. Two changes to one pair made by different threads may be heard in either order, so listeners treat
 * events as hints and the graph as the truth: the feed re-checks every follow when it reads.
 */
public interface GraphListener {

    /** {@code follower} now follows {@code followee}, which is public. */
    default void followed(String follower, String followee) {
    }

    /** {@code owner} approved the request of {@code requester}, who now follows them. */
    default void accepted(String requester, String owner) {
    }

    /** The follow ended: an unfollow, a removal by the followee, or a block. */
    default void unfollowed(String follower, String followee) {
    }

    /** {@code requester} asked to follow the private account {@code owner}. */
    default void requested(String requester, String owner) {
    }

    default void blocked(String blocker, String blocked) {
    }
}
