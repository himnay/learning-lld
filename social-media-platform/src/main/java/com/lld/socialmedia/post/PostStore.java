package com.lld.socialmedia.post;

import com.lld.socialmedia.SocialException;

import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.Map;
import java.util.NavigableMap;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentSkipListMap;

/**
 * Posts by id, each author's outbox (every post they wrote, newest first) and the pulled outboxes (only the posts
 * that were not pushed, which readers merge in when they read). In production: a posts table keyed by id, and an
 * outbox table partitioned by author and clustered by id descending.
 */
public final class PostStore {

    private final Map<Long, Post> byId = new ConcurrentHashMap<>();
    private final Map<String, NavigableMap<Long, Post>> outboxes = new ConcurrentHashMap<>();
    private final Map<String, NavigableMap<Long, Post>> pulledOutboxes = new ConcurrentHashMap<>();
    private final Map<String, Long> reposts = new ConcurrentHashMap<>();

    void add(Post post) {
        byId.put(post.id(), post);
        outboxFor(outboxes, post.author()).put(post.id(), post);
        if (post.pulled()) {
            outboxFor(pulledOutboxes, post.author()).put(post.id(), post);
        }
        if (post.kind() == Post.Kind.REPLY) {
            Post parent = require(post.parentId());
            parent.children.add(post.id());
            parent.liveReplies.incrementAndGet();
        }
        if (post.kind() == Post.Kind.REPOST) {
            reposts.put(repostKey(post.author(), post.repostOf()), post.id());
            require(post.repostOf()).reposters.add(post.author());
        }
    }

    /** Undoes a repost's index entries; the repost itself stays, deleted. */
    void removeRepost(Post repost) {
        reposts.remove(repostKey(repost.author(), repost.repostOf()), repost.id());
        require(repost.repostOf()).reposters.remove(repost.author());
    }

    public Post get(long id) {
        return byId.get(id);
    }

    /** Unknown ids read like hidden ones, so probing ids reveals nothing. */
    public Post require(long id) {
        Post post = byId.get(id);
        if (post == null) {
            throw new SocialException("This post is unavailable");
        }
        return post;
    }

    /** The original behind a repost; any other post is its own original. */
    public Post original(Post post) {
        return post.kind() == Post.Kind.REPOST ? require(post.repostOf()) : post;
    }

    /** Every post by {@code author}, newest first. */
    public NavigableMap<Long, Post> outbox(String author) {
        return Collections.unmodifiableNavigableMap(outboxes.getOrDefault(author, Collections.emptyNavigableMap()));
    }

    /** The posts by {@code author} that were not pushed, newest first. */
    public NavigableMap<Long, Post> pulledOutbox(String author) {
        return Collections.unmodifiableNavigableMap(pulledOutboxes.getOrDefault(author, Collections.emptyNavigableMap()));
    }

    /** Authors with at least one pulled post: celebrities, and former celebrities whose pulled posts still matter. */
    public Set<String> pulledAuthors() {
        return Collections.unmodifiableSet(pulledOutboxes.keySet());
    }

    public Long repostId(String user, long originalId) {
        return reposts.get(repostKey(user, originalId));
    }

    public Collection<Post> all() {
        return Collections.unmodifiableCollection(byId.values());
    }

    public int repostIndexSize() {
        return reposts.size();
    }

    private static NavigableMap<Long, Post> outboxFor(Map<String, NavigableMap<Long, Post>> boxes, String author) {
        return boxes.computeIfAbsent(author, a -> new ConcurrentSkipListMap<>(Comparator.reverseOrder()));
    }

    private static String repostKey(String user, long originalId) {
        return user + "\u0000" + originalId;
    }
}
