package com.lld.socialmedia.post;

import com.lld.socialmedia.Listeners;
import com.lld.socialmedia.Settings;
import com.lld.socialmedia.SocialException;
import com.lld.socialmedia.graph.SocialGraph;
import com.lld.socialmedia.id.Snowflake;
import com.lld.socialmedia.user.UserService;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Posts, replies, reposts, likes, edits and deletes, and reading one post or one conversation.
 *
 * <p>Each author's writes are serialised by a lock of their own: the idempotency check, the rate limit and the insert
 * are one step, so two retries of one request cannot both create a post, and one user's reposts cannot race each
 * other. Different authors never contend. Listeners (feed, trending, notifications) run after the lock is released.
 */
public final class PostService {

    public static final Duration EDIT_WINDOW = Duration.ofMinutes(30);
    public static final int MAX_EDITS = 5;
    public static final Duration KEY_TTL = Duration.ofHours(24);

    private record Keyed(String fingerprint, long postId, Instant at) {
    }

    private final Clock clock;
    private final Snowflake ids;
    private final UserService users;
    private final SocialGraph graph;
    private final PostStore store;
    private final Visibility visibility;
    private final RateLimiter limiter;
    private final Listeners<PostListener> listeners = new Listeners<>();
    private final Map<String, Map<String, Keyed>> keys = new ConcurrentHashMap<>();
    private final Map<String, Object> locks = new ConcurrentHashMap<>();

    public PostService(Clock clock, Settings settings, Snowflake ids, UserService users, SocialGraph graph,
                       PostStore store, Visibility visibility) {
        this.clock = clock;
        this.ids = ids;
        this.users = users;
        this.graph = graph;
        this.store = store;
        this.visibility = visibility;
        this.limiter = new RateLimiter(clock, settings.postBurst(), settings.postEvery());
    }

    public void addListener(PostListener listener) {
        listeners.add(listener);
    }

    /** Post events some listener failed on: the write itself stood, and the other listeners still ran. */
    public List<String> deadLetters() {
        return listeners.deadLetters();
    }

    /** Publishes a post, or a reply when the draft names a parent. */
    public Post publish(Draft draft) {
        String author = handle(draft.author());
        String text = TextParser.clean(draft.text());
        Post parent = draft.replyTo() == null ? null : store.original(store.require(draft.replyTo()));
        String fingerprint = String.join("\u0000", text, draft.audience().name(), draft.replyPolicy().name(),
                String.valueOf(parent == null ? null : parent.id()));
        final Post post;
        synchronized (lock(author)) {
            if (draft.key() != null) {
                Keyed seen = live(author, draft.key());
                if (seen != null) {
                    if (!seen.fingerprint().equals(fingerprint)) {
                        throw new SocialException("The key " + draft.key() + " was already used for a different post");
                    }
                    return store.require(seen.postId());
                }
            }
            if (parent != null && !visibility.canReply(author, visible(author, parent))) {
                String rootAuthor = store.require(parent.rootId()).author();
                throw new SocialException("@" + rootAuthor + " limited who can reply to this conversation");
            }
            throttle(author);
            users.touch(author);
            Instant now = clock.instant();
            Post.Version version = version(text, now);
            boolean pulled = graph.isCelebrity(author);
            post = parent == null
                    ? Post.original(ids.next(), author, version, draft.audience(), draft.replyPolicy(), pulled)
                    : Post.reply(ids.next(), author, version, draft.audience(), parent, pulled);
            store.add(post);
            if (draft.key() != null) {
                keys.computeIfAbsent(author, a -> new ConcurrentHashMap<>())
                        .put(draft.key(), new Keyed(fingerprint, post.id(), now));
            }
        }
        listeners.emit(() -> "published " + post, l -> l.published(post));
        return post;
    }

    /** Reposts the original behind {@code postId}. Reposting twice returns the first repost. */
    public Post repost(String user, long postId) {
        String reposter = handle(user);
        Post original = visible(reposter, store.original(store.require(postId)));
        if (!visibility.canRepost(reposter, original)) {
            throw new SocialException("Only public posts from public accounts can be reposted");
        }
        final Post repost;
        synchronized (lock(reposter)) {
            Long existing = store.repostId(reposter, original.id());
            if (existing != null) {
                return store.require(existing);
            }
            throttle(reposter);
            users.touch(reposter);
            repost = Post.repost(ids.next(), reposter, original, clock.instant(), graph.isCelebrity(reposter));
            store.add(repost);
        }
        listeners.emit(() -> "published " + repost, l -> l.published(repost));
        return repost;
    }

    /** Returns false if the user had not reposted it. */
    public boolean undoRepost(String user, long postId) {
        String reposter = handle(user);
        Post original = store.original(store.require(postId));
        final Post repost;
        synchronized (lock(reposter)) {
            Long id = store.repostId(reposter, original.id());
            if (id == null) {
                return false;
            }
            repost = store.require(id);
            store.removeRepost(repost);
            repost.markDeleted();
        }
        listeners.emit(() -> "deleted " + repost, l -> l.deleted(repost));
        return true;
    }

    /** Likes the original behind {@code postId}. Returns false if it was already liked. */
    public boolean like(String user, long postId) {
        String liker = handle(user);
        Post post = visible(liker, store.original(store.require(postId)));
        if (!post.likers.add(liker)) {
            return false;
        }
        users.touch(liker);
        listeners.emit(() -> "@" + liker + " liked " + post, l -> l.liked(liker, post));
        return true;
    }

    /** A like can always be taken back, even from a post the user can no longer see. */
    public boolean unlike(String user, long postId) {
        String liker = handle(user);
        Post post = store.original(store.require(postId));
        if (!post.likers.remove(liker)) {
            return false;
        }
        listeners.emit(() -> "@" + liker + " unliked " + post, l -> l.unliked(liker, post));
        return true;
    }

    /**
     * Replaces the text, keeping every version. Allowed for {@link #EDIT_WINDOW} after posting and at most
     * {@link #MAX_EDITS} times. Timelines hold ids, so every feed shows the new text at once; hashtags are re-read but
     * trending counts are not changed, so an edit cannot be used to push a tag.
     */
    public Post edit(String user, long postId, String newText) {
        String author = handle(user);
        Post post = store.require(postId);
        if (!post.author().equals(author)) {
            throw new SocialException("Only @" + visible(author, post).author() + " can edit this post");
        }
        if (post.kind() == Post.Kind.REPOST) {
            throw new SocialException("A repost has no text to edit");
        }
        String text = TextParser.clean(newText);
        Set<String> newlyMentioned = new LinkedHashSet<>();
        synchronized (post) {
            if (post.deleted()) {
                throw new SocialException("This post was deleted");
            }
            if (clock.instant().isAfter(post.createdAt().plus(EDIT_WINDOW))) {
                throw new SocialException("A post can only be edited in the first " + EDIT_WINDOW.toMinutes() + " minutes");
            }
            if (post.edits() >= MAX_EDITS) {
                throw new SocialException("A post can be edited at most " + MAX_EDITS + " times");
            }
            if (post.text().equals(text)) {
                throw new SocialException("The text is unchanged");
            }
            Set<String> mentionedBefore = new HashSet<>();
            post.versions().forEach(version -> mentionedBefore.addAll(version.mentions()));
            Post.Version version = version(text, clock.instant());
            post.addVersion(version);
            version.mentions().stream().filter(handle -> !mentionedBefore.contains(handle)).forEach(newlyMentioned::add);
        }
        listeners.emit(() -> "edited " + post, l -> l.edited(post, newlyMentioned));
        return post;
    }

    /**
     * Deletes a post (a repost: undoes it). The post stays as a tombstone: feeds skip it when they read, and its
     * conversation keeps its shape. Returns false if it was already deleted.
     */
    public boolean delete(String user, long postId) {
        String author = handle(user);
        Post post = store.require(postId);
        if (!post.author().equals(author)) {
            throw new SocialException("Only @" + visible(author, post).author() + " can delete this post");
        }
        if (post.kind() == Post.Kind.REPOST) {
            return undoRepost(author, post.repostOf());
        }
        if (!post.markDeleted()) {
            return false;
        }
        if (post.kind() == Post.Kind.REPLY) {
            store.require(post.parentId()).liveReplies.decrementAndGet();
        }
        listeners.emit(() -> "deleted " + post, l -> l.deleted(post));
        return true;
    }

    public PostView view(String viewer, long postId) {
        String reader = handle(viewer);
        return PostView.of(visible(reader, store.original(store.require(postId))), store);
    }

    /**
     * The whole conversation that {@code postId} belongs to, depth first from its root, replies oldest first. Hidden and
     * deleted posts keep a placeholder line only when visible replies hang below them.
     */
    public List<ThreadLine> thread(String viewer, long postId) {
        String reader = handle(viewer);
        Post any = store.original(store.require(postId));
        Post root = store.require(any.rootId());
        List<ThreadLine> lines = new ArrayList<>();
        walk(reader, root, 0, lines);
        return lines;
    }

    /** The posts' invariants, checked at rest. Empty when all hold. */
    public List<String> check() {
        List<String> problems = new ArrayList<>();
        int liveReposts = 0;
        for (Post post : store.all()) {
            long live = post.children().stream().filter(child -> !store.require(child).deleted()).count();
            if (post.replyCount() != live) {
                problems.add(post + " counts " + post.replyCount() + " replies but has " + live);
            }
            for (String liker : post.likers) {
                if (!users.exists(liker)) {
                    problems.add(post + " is liked by unknown @" + liker);
                }
            }
            for (String reposter : post.reposters) {
                Long id = store.repostId(reposter, post.id());
                if (id == null || store.require(id).deleted()) {
                    problems.add("@" + reposter + " counts as reposting " + post + " without a live repost");
                }
            }
            if (post.kind() == Post.Kind.REPOST && !post.deleted()) {
                liveReposts++;
                Long indexed = store.repostId(post.author(), post.repostOf());
                if (indexed == null || indexed != post.id()) {
                    problems.add(post + " is live but not indexed");
                }
            }
            if (post.kind() != Post.Kind.REPOST && post.edits() > MAX_EDITS) {
                problems.add(post + " was edited " + post.edits() + " times");
            }
        }
        if (store.repostIndexSize() != liveReposts) {
            problems.add("The repost index holds " + store.repostIndexSize() + " entries for " + liveReposts + " live reposts");
        }
        return problems;
    }

    private boolean walk(String reader, Post post, int depth, List<ThreadLine> lines) {
        int slot = lines.size();
        lines.add(null);
        boolean visibleBelow = false;
        for (long child : post.children()) {
            visibleBelow |= walk(reader, store.require(child), depth + 1, lines);
        }
        if (visibility.canSee(reader, post)) {
            lines.set(slot, new ThreadLine(depth, PostView.of(post, store), null));
            return true;
        }
        if (visibleBelow) {
            String placeholder = post.deleted() && visibility.couldSee(reader, post)
                    ? "This post was deleted" : "This post is unavailable";
            lines.set(slot, new ThreadLine(depth, null, placeholder));
            return true;
        }
        lines.remove(slot);
        return false;
    }

    /** The post, or the reason the reader cannot have it. "Deleted" is only said to those who could have seen it. */
    private Post visible(String reader, Post post) {
        if (post.deleted() && visibility.couldSee(reader, post)) {
            throw new SocialException("This post was deleted");
        }
        if (!visibility.canSee(reader, post)) {
            throw new SocialException("This post is unavailable");
        }
        return post;
    }

    private Post.Version version(String text, Instant at) {
        Set<String> mentions = new LinkedHashSet<>();
        TextParser.mentions(text).stream().filter(users::exists).forEach(mentions::add);
        return new Post.Version(text, TextParser.hashtags(text), Collections.unmodifiableSet(mentions), at);
    }

    private void throttle(String user) {
        Duration wait = limiter.acquire(user);
        if (!wait.isZero()) {
            long seconds = (wait.toMillis() + 999) / 1000;
            throw new SocialException("You are posting too fast: try again in " + seconds + " s");
        }
    }

    private Keyed live(String author, String key) {
        Map<String, Keyed> mine = keys.get(author);
        if (mine == null) {
            return null;
        }
        Instant oldest = clock.instant().minus(KEY_TTL);
        mine.values().removeIf(keyed -> keyed.at().isBefore(oldest));
        return mine.get(key);
    }

    private Object lock(String author) {
        return locks.computeIfAbsent(author, a -> new Object());
    }

    private String handle(String user) {
        return users.user(user).handle();
    }
}
