package com.lld.socialmedia.post;

import java.time.Instant;
import java.util.Set;

/**
 * A post as a reader sees it now: the newest version of the text and current counts.
 *
 * @param replyTo    the parent's id for a reply, otherwise null
 * @param replyingTo the parent's author for a reply, otherwise null
 */
public record PostView(long id, String author, Post.Kind kind, String text, Set<String> hashtags, Long replyTo,
                       String replyingTo, Audience audience, int likes, int reposts, int replies, Instant createdAt,
                       boolean edited) {

    public static PostView of(Post post, PostStore store) {
        Post parent = post.kind() == Post.Kind.REPLY ? store.get(post.parentId()) : null;
        return new PostView(post.id(), post.author(), post.kind(), post.text(), post.hashtags(),
                parent == null ? null : parent.id(), parent == null ? null : parent.author(), post.audience(),
                post.likeCount(), post.repostCount(), post.replyCount(), post.createdAt(), post.edits() > 0);
    }
}
