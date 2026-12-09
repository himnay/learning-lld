package com.lld.socialmedia.post;

import com.lld.socialmedia.graph.SocialGraph;

/**
 * The one place that decides who may see a post. Every reader asks it (feeds, profiles, threads, notifications,
 * replies, reposts and likes), and it is asked when content is read, never only when it is written: a block, an
 * unfollow, a switch to private or a change to a close-friends list applies to old posts at once.
 *
 * <ul>
 *   <li>Deleted posts are seen by no one.</li>
 *   <li>Blocks hide everything both ways. A private account shows its posts only to approved followers.</li>
 *   <li>Within that, the post's {@link Audience} applies, evaluated against the graph as it is now.</li>
 *   <li>A reply is seen only by those who may see its conversation's root, even if the root was deleted since: a
 *       public reply must not leak a followers-only conversation.</li>
 *   <li>A repost is seen by those who may see the original and are not blocked by, or blocking, the reposter.</li>
 * </ul>
 */
public final class Visibility {

    private final SocialGraph graph;
    private final PostStore store;

    public Visibility(SocialGraph graph, PostStore store) {
        this.graph = graph;
        this.store = store;
    }

    public boolean canSee(String viewer, Post post) {
        if (post.deleted()) {
            return false;
        }
        if (post.kind() == Post.Kind.REPOST) {
            return !graph.blockedEitherWay(viewer, post.author()) && canSee(viewer, store.require(post.repostOf()));
        }
        return couldSee(viewer, post);
    }

    /**
     * Whether {@code viewer} could see the post if it had not been deleted. Only they may be told "This post was
     * deleted"; everyone else hears "This post is unavailable", as for an id that never existed.
     */
    public boolean couldSee(String viewer, Post post) {
        return switch (post.kind()) {
            case ORIGINAL -> audienceAllows(viewer, post);
            case REPLY -> audienceAllows(viewer, post) && audienceAllows(viewer, store.require(post.rootId()));
            case REPOST -> !graph.blockedEitherWay(viewer, post.author()) && couldSee(viewer, store.require(post.repostOf()));
        };
    }

    /** Whether {@code viewer} may see {@code author}'s posts at all: not blocked, and public or followed. */
    public boolean canSeeAccount(String viewer, String author) {
        if (viewer.equals(author)) {
            return true;
        }
        if (graph.blockedEitherWay(viewer, author)) {
            return false;
        }
        return !graph.isPrivate(author) || graph.follows(viewer, author);
    }

    /** A repost carries a post beyond its author's followers, so only public posts of public accounts qualify. */
    public boolean canRepost(String user, Post original) {
        return canSee(user, original) && original.audience() == Audience.PUBLIC && !graph.isPrivate(original.author());
    }

    /** Applies the root's {@link ReplyPolicy} to a reply anywhere in its conversation. */
    public boolean canReply(String user, Post parent) {
        if (!canSee(user, parent)) {
            return false;
        }
        Post root = store.require(parent.rootId());
        if (user.equals(root.author())) {
            return true;
        }
        return switch (root.replyPolicy()) {
            case EVERYONE -> true;
            case FOLLOWED -> graph.follows(root.author(), user);
            case MENTIONED -> root.mentions().contains(user);
        };
    }

    /** Account and audience rules, ignoring deletion: used for conversation roots, which govern even once deleted. */
    private boolean audienceAllows(String viewer, Post post) {
        String author = post.author();
        if (viewer.equals(author)) {
            return true;
        }
        if (!canSeeAccount(viewer, author)) {
            return false;
        }
        return switch (post.audience()) {
            case PUBLIC -> true;
            case FOLLOWERS -> graph.follows(viewer, author);
            // Close friends are kept a subset of followers, so membership implies a follow.
            case CLOSE_FRIENDS -> graph.isCloseFriend(author, viewer);
        };
    }
}
