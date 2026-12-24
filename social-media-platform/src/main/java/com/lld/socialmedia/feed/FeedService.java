package com.lld.socialmedia.feed;

import com.lld.socialmedia.Settings;
import com.lld.socialmedia.SocialException;
import com.lld.socialmedia.graph.GraphListener;
import com.lld.socialmedia.graph.SocialGraph;
import com.lld.socialmedia.post.Audience;
import com.lld.socialmedia.post.Post;
import com.lld.socialmedia.post.PostListener;
import com.lld.socialmedia.post.PostStore;
import com.lld.socialmedia.post.PostView;
import com.lld.socialmedia.post.Visibility;
import com.lld.socialmedia.user.UserService;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Home timelines with hybrid fan-out, the "latest" and "top" feeds, and profiles.
 *
 * <p><b>Write path.</b> A post by an ordinary account is pushed: its id goes into every follower's timeline, on the
 * fan-out executor (a queue and workers in production), so posting returns at once. A planner task pages through the
 * followers and queues delivery tasks of {@link Settings#fanoutBatch()} followers each. A celebrity's post is pulled: it
 * is written once, to the author's pulled outbox, and every reader merges the pulled outboxes of the celebrities they
 * follow when they read. Followers inactive for {@link Settings#inactiveAfter()} are skipped and their timeline is
 * marked stale, then rebuilt by a k-way merge of their followees' outboxes when they come back.
 *
 * <p><b>Read path.</b> A read merges, newest first: the reader's timeline, their own outbox (so they see their own post
 * before its fan-out finishes: read-your-writes) and the pulled outboxes of the celebrities they follow. Every entry
 * then passes the read-time checks: still followed, not muted, visible, and a reply only if the reader also follows
 * the account replied to. Writes are hints; these checks are the truth, which is why an unfollow racing a fan-out, or
 * a block, or a switch to private, can never show a post it should hide.
 *
 * <p><b>Pages.</b> "Latest" pages by id: the cursor is the last entry shown, so new posts arriving at the top never
 * shift or repeat a page. "Top" ranks a session once, freezes its order for {@link Settings#sessionTtl()} and pages
 * through it, so changing scores cannot reorder posts under a scrolling reader.
 */
public final class FeedService implements PostListener, GraphListener {

    /** A page examines at most this many entries per item asked for, so a feed full of hidden posts cannot stall. */
    public static final int SCAN_PER_ITEM = 20;
    /** "99+": counting new posts stops here. */
    public static final int MAX_NEW = 99;
    public static final int MAX_PAGE = 100;

    private record Session(long id, String owner, Instant expiresAt, List<Long> entries) {
    }

    private final Clock clock;
    private final Settings settings;
    private final UserService users;
    private final SocialGraph graph;
    private final PostStore store;
    private final Visibility visibility;
    private final Executor fanout;
    private final Affinity affinity = new Affinity();
    private final Ranker ranker = new Ranker(affinity);
    private final Map<String, Timeline> timelines = new ConcurrentHashMap<>();
    private final Map<Long, Session> sessions = new ConcurrentHashMap<>();
    private final AtomicLong sessionIds = new AtomicLong();
    private final AtomicLong timelineWrites = new AtomicLong();
    private final AtomicLong rebuilds = new AtomicLong();

    public FeedService(Clock clock, Settings settings, UserService users, SocialGraph graph, PostStore store,
                       Visibility visibility, Executor fanout) {
        this.clock = clock;
        this.settings = settings;
        this.users = users;
        this.graph = graph;
        this.store = store;
        this.visibility = visibility;
        this.fanout = fanout;
    }

    // ---- write path ------------------------------------------------------------------------------------------------

    @Override
    public void published(Post post) {
        if (post.kind() == Post.Kind.REPLY) {
            affinity.record(post.author(), store.require(post.parentId()).author());
        } else if (post.kind() == Post.Kind.REPOST) {
            affinity.record(post.author(), store.require(post.repostOf()).author());
        }
        if (!post.pulled()) {
            fanout.execute(() -> plan(post));
        }
    }

    @Override
    public void liked(String user, Post post) {
        affinity.record(user, post.author());
    }

    @Override
    public void followed(String follower, String followee) {
        backfill(follower, followee);
    }

    @Override
    public void accepted(String requester, String owner) {
        backfill(requester, owner);
    }

    /**
     * Drops the followee's entries now, to free the space they take. Only an optimisation: a fan-out still in flight
     * may add an entry back, and the read-time follow check hides it. If the follower has followed again and this event
     * arrives late, the entries are put back.
     */
    @Override
    public void unfollowed(String follower, String followee) {
        timeline(follower).removeIf(id -> {
            Post post = store.get(id);
            return post != null && post.author().equals(followee);
        });
        if (graph.follows(follower, followee)) {
            backfill(follower, followee);
        }
    }

    /**
     * Stage one of a fan-out: pages through the audience and queues one delivery task per
     * {@link Settings#fanoutBatch()} followers. Small tasks can be retried alone and spread over workers, so an
     * account with 9,999 followers is ten independent tasks rather than one long one.
     */
    private void plan(Post post) {
        Collection<String> audience = post.audience() == Audience.CLOSE_FRIENDS
                ? graph.closeFriends(post.author())
                : graph.followers(post.author());
        List<String> batch = new ArrayList<>(settings.fanoutBatch());
        for (String follower : audience) {
            batch.add(follower);
            if (batch.size() == settings.fanoutBatch()) {
                queueDelivery(post, batch);
                batch = new ArrayList<>(settings.fanoutBatch());
            }
        }
        if (!batch.isEmpty()) {
            queueDelivery(post, batch);
        }
    }

    private void queueDelivery(Post post, List<String> followers) {
        List<String> recipients = List.copyOf(followers);
        fanout.execute(() -> deliver(post, recipients));
    }

    /**
     * Stage two: writes the post's id into each recipient's timeline. A recipient may have unfollowed since the batch
     * was planned; the entry is then written anyway and hidden when read, which is cheaper than re-checking here and
     * is needed regardless, because an unfollow can also land after this write.
     */
    private void deliver(Post post, List<String> recipients) {
        for (String follower : recipients) {
            Timeline timeline = timeline(follower);
            if (users.inactive(follower, settings.inactiveAfter())) {
                timeline.markStale();
                continue;
            }
            timeline.add(post.id());
            timelineWrites.incrementAndGet();
        }
    }

    /** Copies the followee's newest pushed posts into the new follower's timeline. Pulled ones are merged on read. */
    private void backfill(String follower, String followee) {
        List<Long> recent = store.outbox(followee).values().stream()
                .filter(post -> !post.pulled() && !post.deleted())
                .limit(settings.followBackfill())
                .map(Post::id)
                .toList();
        timeline(follower).addAll(recent);
    }

    // ---- read path -------------------------------------------------------------------------------------------------

    /** Newest first. {@code cursor}: null for the first page, then the previous page's {@link FeedPage#nextCursor()}. */
    public FeedPage latest(String user, String cursor, int limit) {
        String reader = handle(user);
        checkLimit(limit);
        long before = cursor == null ? Long.MAX_VALUE : position(cursor, 'L');
        prepare(reader);
        Iterator<Long> merged = merged(reader, before);
        List<FeedItem> items = new ArrayList<>();
        Set<Long> shown = new HashSet<>();
        long scanned = before;
        int budget = limit * SCAN_PER_ITEM;
        while (items.size() < limit && budget-- > 0 && merged.hasNext()) {
            scanned = merged.next();
            FeedItem item = item(reader, scanned);
            if (item != null && shown.add(item.post().id())) {
                items.add(item);
            }
        }
        return new FeedPage(items, merged.hasNext() ? "L" + scanned : null);
    }

    /**
     * Ranked. The first call (null cursor) opens a session: up to {@link Settings#sessionSize()} entries, ranked once and
     * frozen. Later pages read the frozen order, re-checking each entry, so a post deleted or hidden since is skipped.
     */
    public FeedPage top(String user, String cursor, int limit) {
        String reader = handle(user);
        checkLimit(limit);
        Session session;
        int offset;
        if (cursor == null) {
            prepare(reader);
            session = open(reader);
            offset = 0;
        } else {
            long[] parts = sessionCursor(cursor);
            session = sessions.get(parts[0]);
            if (session != null && !clock.instant().isBefore(session.expiresAt())) {
                sessions.remove(session.id());
                session = null;
            }
            if (session == null) {
                throw new SocialException("This feed has expired: refresh to see the latest posts");
            }
            if (!session.owner().equals(reader) || parts[1] > session.entries().size()) {
                throw new SocialException("This cursor is not valid");
            }
            offset = (int) parts[1];
        }
        List<FeedItem> items = new ArrayList<>();
        int next = offset;
        while (items.size() < limit && next < session.entries().size()) {
            FeedItem item = item(reader, session.entries().get(next++));
            if (item != null) {
                items.add(item);
            }
        }
        return new FeedPage(items, next < session.entries().size() ? "T" + session.id() + "." + next : null);
    }

    /** How many entries newer than {@code newestSeen} the reader would see, up to {@link #MAX_NEW}. */
    public int newSince(String user, long newestSeen) {
        String reader = handle(user);
        Iterator<Long> merged = merged(reader, Long.MAX_VALUE);
        Set<Long> shown = new HashSet<>();
        int budget = MAX_NEW * SCAN_PER_ITEM;
        while (shown.size() < MAX_NEW && budget-- > 0 && merged.hasNext()) {
            long id = merged.next();
            if (id <= newestSeen) {
                break;
            }
            FeedItem item = item(reader, id);
            if (item != null) {
                shown.add(item.post().id());
            }
        }
        return shown.size();
    }

    /** {@code author}'s posts and reposts, newest first, as {@code viewer} may see them. Replies are left out. */
    public FeedPage profile(String viewer, String author, String cursor, int limit) {
        String reader = handle(viewer);
        String owner = handle(author);
        checkLimit(limit);
        if (!reader.equals(owner)) {
            if (graph.hasBlocked(owner, reader)) {
                throw new SocialException("@" + owner + " has blocked you");
            }
            if (graph.hasBlocked(reader, owner)) {
                throw new SocialException("You blocked @" + owner);
            }
            if (!visibility.canSeeAccount(reader, owner)) {
                throw new SocialException("@" + owner + "'s posts are protected");
            }
        }
        long before = cursor == null ? Long.MAX_VALUE : position(cursor, 'P');
        Iterator<Post> posts = store.outbox(owner).tailMap(before, false).values().iterator();
        List<FeedItem> items = new ArrayList<>();
        long scanned = before;
        while (items.size() < limit && posts.hasNext()) {
            Post entry = posts.next();
            scanned = entry.id();
            if (entry.kind() != Post.Kind.REPLY && visibility.canSee(reader, entry)) {
                Post shown = store.original(entry);
                items.add(new FeedItem(entry.id(), PostView.of(shown, store),
                        entry.kind() == Post.Kind.REPOST ? owner : null));
            }
        }
        return new FeedPage(items, posts.hasNext() ? "P" + scanned : null);
    }

    // ---- inspection ------------------------------------------------------------------------------------------------

    public int timelineSize(String user) {
        return timeline(handle(user)).size();
    }

    public boolean timelineStale(String user) {
        return timeline(handle(user)).stale();
    }

    /** Timeline entries written by fan-outs so far: what pulling saves. */
    public long timelineWrites() {
        return timelineWrites.get();
    }

    public long rebuilds() {
        return rebuilds.get();
    }

    public int affinity(String from, String to) {
        return affinity.score(handle(from), handle(to));
    }

    public List<String> check() {
        List<String> problems = new ArrayList<>();
        timelines.forEach((owner, timeline) -> {
            List<Long> ids = timeline.snapshot();
            if (ids.size() > settings.timelineCapacity()) {
                problems.add("@" + owner + "'s timeline holds " + ids.size() + " entries, above its capacity");
            }
            for (long id : ids) {
                Post post = store.get(id);
                if (post == null) {
                    problems.add("@" + owner + "'s timeline holds unknown post " + id);
                } else if (post.pulled()) {
                    problems.add("@" + owner + "'s timeline holds pulled post " + id);
                } else if (post.author().equals(owner)) {
                    problems.add("@" + owner + "'s timeline holds their own post " + id);
                }
            }
        });
        return problems;
    }

    // ---- internals -------------------------------------------------------------------------------------------------

    /** Marks the reader active, then rebuilds their timeline if pushes skipped it while they were away. */
    private void prepare(String reader) {
        users.touch(reader);
        Timeline timeline = timeline(reader);
        if (timeline.takeStale()) {
            rebuild(reader, timeline);
        }
    }

    /**
     * Rebuilds a timeline from the followees' outboxes: a k-way merge that stops at capacity, so the cost is
     * O(F + C log F) for F followees and capacity C, however much they posted. The result is added to what is there,
     * never swapped in, so a push that lands during the rebuild is kept.
     */
    private void rebuild(String reader, Timeline timeline) {
        List<Iterator<Long>> sources = new ArrayList<>();
        for (String followee : graph.following(reader)) {
            sources.add(store.outbox(followee).values().stream()
                    .filter(post -> !post.pulled() && !post.deleted())
                    .map(Post::id)
                    .iterator());
        }
        Iterator<Long> merged = new KWayMerge(sources);
        List<Long> newest = new ArrayList<>();
        while (newest.size() < settings.timelineCapacity() && merged.hasNext()) {
            newest.add(merged.next());
        }
        timeline.addAll(newest);
        rebuilds.incrementAndGet();
    }

    private Session open(String reader) {
        Instant now = clock.instant();
        sessions.values().removeIf(session -> !now.isBefore(session.expiresAt()));
        Iterator<Long> merged = merged(reader, Long.MAX_VALUE);
        List<FeedItem> candidates = new ArrayList<>();
        Set<Long> shown = new HashSet<>();
        int budget = settings.sessionSize() * SCAN_PER_ITEM;
        while (candidates.size() < settings.sessionSize() && budget-- > 0 && merged.hasNext()) {
            FeedItem item = item(reader, merged.next());
            if (item != null && shown.add(item.post().id())) {
                candidates.add(item);
            }
        }
        List<Long> order = ranker.rank(reader, candidates, now).stream().map(FeedItem::sortKey).toList();
        Session session = new Session(sessionIds.incrementAndGet(), reader, now.plus(settings.sessionTtl()), order);
        sessions.put(session.id(), session);
        return session;
    }

    /** The reader's timeline, own outbox and followed pulled outboxes, merged newest first, below {@code before}. */
    private Iterator<Long> merged(String reader, long before) {
        List<Iterator<Long>> sources = new ArrayList<>();
        sources.add(timeline(reader).newestBelow(before));
        sources.add(below(store.outbox(reader), before));
        for (String author : pulledFollowees(reader)) {
            sources.add(below(store.pulledOutbox(author), before));
        }
        return new KWayMerge(sources);
    }

    /** Walks whichever is smaller: the reader's follows or the authors with pulled posts. */
    private List<String> pulledFollowees(String reader) {
        Set<String> pulled = store.pulledAuthors();
        List<String> authors = new ArrayList<>();
        if (graph.followingCount(reader) <= pulled.size()) {
            for (String followee : graph.following(reader)) {
                if (pulled.contains(followee)) {
                    authors.add(followee);
                }
            }
        } else {
            for (String author : pulled) {
                if (!author.equals(reader) && graph.follows(reader, author)) {
                    authors.add(author);
                }
            }
        }
        return authors;
    }

    /** The entry as the reader would see it, or null when a read-time check hides it. */
    private FeedItem item(String reader, long entryId) {
        Post entry = store.get(entryId);
        if (entry == null || entry.deleted()) {
            return null;
        }
        String source = entry.author();
        if (!source.equals(reader) && (!graph.follows(reader, source) || graph.muted(reader, source))) {
            return null;
        }
        if (!visibility.canSee(reader, entry)) {
            return null;
        }
        Post shown = store.original(entry);
        if (!shown.author().equals(reader) && graph.muted(reader, shown.author())) {
            return null;
        }
        if (entry.kind() == Post.Kind.REPLY && !source.equals(reader)) {
            String repliedTo = store.require(entry.parentId()).author();
            if (!repliedTo.equals(reader) && !graph.follows(reader, repliedTo)) {
                return null;
            }
        }
        return new FeedItem(entryId, PostView.of(shown, store), entry.kind() == Post.Kind.REPOST ? source : null);
    }

    private Timeline timeline(String user) {
        return timelines.computeIfAbsent(user, u -> new Timeline(settings.timelineCapacity()));
    }

    private static Iterator<Long> below(NavigableMap<Long, Post> outbox, long before) {
        return outbox.tailMap(before, false).keySet().iterator();
    }

    private static long position(String cursor, char kind) {
        try {
            if (cursor.length() > 1 && cursor.charAt(0) == kind) {
                return Long.parseLong(cursor.substring(1));
            }
        } catch (NumberFormatException ignored) {
            // falls through to the refusal below
        }
        throw new SocialException("This cursor is not valid");
    }

    private static long[] sessionCursor(String cursor) {
        int dot = cursor.indexOf('.');
        try {
            if (cursor.startsWith("T") && dot > 1) {
                long[] parts = {Long.parseLong(cursor.substring(1, dot)), Long.parseLong(cursor.substring(dot + 1))};
                if (parts[1] >= 0) {
                    return parts;
                }
            }
        } catch (NumberFormatException ignored) {
            // falls through to the refusal below
        }
        throw new SocialException("This cursor is not valid");
    }

    private static void checkLimit(int limit) {
        if (limit < 1 || limit > MAX_PAGE) {
            throw new SocialException("A page holds 1 to " + MAX_PAGE + " posts");
        }
    }

    private String handle(String user) {
        return users.user(user).handle();
    }
}
