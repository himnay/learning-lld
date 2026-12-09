package com.lld.socialmedia.post;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.NavigableSet;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentSkipListSet;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * An original post, a reply or a repost. A repost is a post too, with no text of its own and a pointer to the
 * original: timelines then hold one kind of entry (a post id), and undoing a repost is deleting it.
 *
 * <p>{@link #pulled()} records how the post was distributed, decided once when it was written: a celebrity's posts
 * are pulled by readers instead of pushed to followers. Recording it on the post, rather than asking whether the author
 * is a celebrity now, keeps posts from vanishing when an author crosses the threshold in either direction.
 */
public final class Post {

    public enum Kind { ORIGINAL, REPLY, REPOST }

    /** One version of the text. An edit adds a version; the newest is shown. */
    public record Version(String text, Set<String> hashtags, Set<String> mentions, Instant at) {
    }

    private final long id;
    private final String author;
    private final Kind kind;
    private final long parentId;
    private final long rootId;
    private final long repostOf;
    private final Audience audience;
    private final ReplyPolicy replyPolicy;
    private final Instant createdAt;
    private final boolean pulled;
    private final List<Version> versions = new ArrayList<>();
    private volatile Version current;
    private volatile boolean deleted;
    final Set<String> likers = ConcurrentHashMap.newKeySet();
    final Set<String> reposters = ConcurrentHashMap.newKeySet();
    final NavigableSet<Long> children = new ConcurrentSkipListSet<>();
    final AtomicInteger liveReplies = new AtomicInteger();

    private Post(long id, String author, Kind kind, long parentId, long rootId, long repostOf, Audience audience,
                 ReplyPolicy replyPolicy, Version first, Instant createdAt, boolean pulled) {
        this.id = id;
        this.author = author;
        this.kind = kind;
        this.parentId = parentId;
        this.rootId = rootId;
        this.repostOf = repostOf;
        this.audience = audience;
        this.replyPolicy = replyPolicy;
        this.createdAt = createdAt;
        this.pulled = pulled;
        this.versions.add(first);
        this.current = first;
    }

    static Post original(long id, String author, Version text, Audience audience, ReplyPolicy policy, boolean pulled) {
        return new Post(id, author, Kind.ORIGINAL, 0, id, 0, audience, policy, text, text.at(), pulled);
    }

    static Post reply(long id, String author, Version text, Audience audience, Post parent, boolean pulled) {
        return new Post(id, author, Kind.REPLY, parent.id, parent.rootId, 0, audience, ReplyPolicy.EVERYONE, text,
                text.at(), pulled);
    }

    static Post repost(long id, String reposter, Post original, Instant at, boolean pulled) {
        Version empty = new Version("", Set.of(), Set.of(), at);
        return new Post(id, reposter, Kind.REPOST, 0, id, original.id, Audience.PUBLIC, ReplyPolicy.EVERYONE, empty, at,
                pulled);
    }

    public long id() {
        return id;
    }

    public String author() {
        return author;
    }

    public Kind kind() {
        return kind;
    }

    /** The post replied to, or 0. */
    public long parentId() {
        return parentId;
    }

    /** The first post of the conversation: the post itself unless it is a reply. */
    public long rootId() {
        return rootId;
    }

    /** The reposted original, or 0. */
    public long repostOf() {
        return repostOf;
    }

    public Audience audience() {
        return audience;
    }

    public ReplyPolicy replyPolicy() {
        return replyPolicy;
    }

    public Instant createdAt() {
        return createdAt;
    }

    public boolean pulled() {
        return pulled;
    }

    public String text() {
        return current.text();
    }

    public Set<String> hashtags() {
        return current.hashtags();
    }

    public Set<String> mentions() {
        return current.mentions();
    }

    public synchronized List<Version> versions() {
        return List.copyOf(versions);
    }

    public synchronized int edits() {
        return versions.size() - 1;
    }

    public boolean deleted() {
        return deleted;
    }

    public int likeCount() {
        return likers.size();
    }

    public int repostCount() {
        return reposters.size();
    }

    public int replyCount() {
        return liveReplies.get();
    }

    /** Direct replies in the order they were written, deleted ones included (threads show them as tombstones). */
    public List<Long> children() {
        return List.copyOf(children);
    }

    synchronized void addVersion(Version version) {
        versions.add(version);
        current = version;
    }

    /** Returns false if the post was already deleted. */
    synchronized boolean markDeleted() {
        if (deleted) {
            return false;
        }
        deleted = true;
        return true;
    }

    @Override
    public String toString() {
        return kind + " " + id + " by @" + author;
    }
}
