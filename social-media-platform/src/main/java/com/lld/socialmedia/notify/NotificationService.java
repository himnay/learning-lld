package com.lld.socialmedia.notify;

import com.lld.socialmedia.graph.GraphListener;
import com.lld.socialmedia.graph.SocialGraph;
import com.lld.socialmedia.post.Post;
import com.lld.socialmedia.post.PostListener;
import com.lld.socialmedia.post.PostStore;
import com.lld.socialmedia.post.TextParser;
import com.lld.socialmedia.post.Visibility;
import com.lld.socialmedia.user.UserService;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.SequencedSet;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Notifications with grouping and the rules that keep them from being noise or a leak.
 *
 * <ul>
 *   <li>Unread likes, reposts and follows about the same thing merge: "@cy, @bob and 2 others liked your post".</li>
 *   <li>No one is told about their own actions, or about anyone they block, are blocked by, or mute.</li>
 *   <li>Like, unlike, like again notifies once. An unlike before the recipient has read the notification takes it
 *       back; after reading, what was seen stays seen.</li>
 *   <li>Mentions and replies notify only users who may see the post: a followers-only post mentioning a
 *       non-follower tells them nothing.</li>
 *   <li>Blocks, mutes, deletions and privacy changes made later also apply to old notifications, because they are
 *       checked when the inbox is read.</li>
 * </ul>
 */
public final class NotificationService implements PostListener, GraphListener {

    /** Notifications kept per user; older ones are dropped. */
    public static final int KEEP = 200;
    private static final int SNIPPET = 30;

    private static final class Note {
        final long id;
        final NotificationType type;
        final Long postId;
        final SequencedSet<String> actors = new LinkedHashSet<>();
        Instant at;
        boolean read;

        Note(long id, NotificationType type, Long postId, Instant at) {
            this.id = id;
            this.type = type;
            this.postId = postId;
            this.at = at;
        }
    }

    private record Snapshot(long id, NotificationType type, Long postId, List<String> actors, Instant at, boolean read) {
    }

    private static final class Inbox {
        final Deque<Note> notes = new ArrayDeque<>();
        final Set<String> delivered = new HashSet<>();
    }

    private final Clock clock;
    private final UserService users;
    private final SocialGraph graph;
    private final PostStore store;
    private final Visibility visibility;
    private final Map<String, Inbox> inboxes = new ConcurrentHashMap<>();
    private final AtomicLong ids = new AtomicLong();

    public NotificationService(Clock clock, UserService users, SocialGraph graph, PostStore store, Visibility visibility) {
        this.clock = clock;
        this.users = users;
        this.graph = graph;
        this.store = store;
        this.visibility = visibility;
    }

    // ---- events ----------------------------------------------------------------------------------------------------

    @Override
    public void followed(String follower, String followee) {
        deliver(followee, NotificationType.FOLLOW, null, follower);
    }

    @Override
    public void accepted(String requester, String owner) {
        deliver(requester, NotificationType.FOLLOW_ACCEPTED, null, owner);
    }

    @Override
    public void unfollowed(String follower, String followee) {
        retract(followee, NotificationType.FOLLOW, null, follower);
    }

    @Override
    public void requested(String requester, String owner) {
        deliver(owner, NotificationType.FOLLOW_REQUEST, null, requester);
    }

    @Override
    public void published(Post post) {
        switch (post.kind()) {
            case REPOST -> deliver(store.require(post.repostOf()).author(), NotificationType.REPOST, post.repostOf(),
                    post.author());
            case REPLY -> {
                String repliedTo = store.require(post.parentId()).author();
                if (visibility.canSee(repliedTo, post)) {
                    deliver(repliedTo, NotificationType.REPLY, post.id(), post.author());
                }
                mention(post, post.mentions(), repliedTo);
            }
            case ORIGINAL -> mention(post, post.mentions(), null);
        }
    }

    @Override
    public void edited(Post post, Set<String> newlyMentioned) {
        String repliedTo = post.kind() == Post.Kind.REPLY ? store.require(post.parentId()).author() : null;
        mention(post, newlyMentioned, repliedTo);
    }

    @Override
    public void liked(String user, Post post) {
        deliver(post.author(), NotificationType.LIKE, post.id(), user);
    }

    @Override
    public void unliked(String user, Post post) {
        retract(post.author(), NotificationType.LIKE, post.id(), user);
    }

    @Override
    public void deleted(Post post) {
        if (post.kind() == Post.Kind.REPOST) {
            retract(store.require(post.repostOf()).author(), NotificationType.REPOST, post.repostOf(), post.author());
        }
    }

    // ---- reading ---------------------------------------------------------------------------------------------------

    /** Newest first, as the user may see them now. */
    public List<Notification> inbox(String user, int limit) {
        String me = users.user(user).handle();
        List<Notification> out = new ArrayList<>();
        for (Snapshot note : snapshot(me)) {
            if (out.size() == limit) {
                break;
            }
            Notification shown = render(me, note);
            if (shown != null) {
                out.add(shown);
            }
        }
        return out;
    }

    public int unreadCount(String user) {
        String me = users.user(user).handle();
        int unread = 0;
        for (Snapshot note : snapshot(me)) {
            if (!note.read() && render(me, note) != null) {
                unread++;
            }
        }
        return unread;
    }

    public void markAllRead(String user) {
        Inbox inbox = inbox(users.user(user).handle());
        synchronized (inbox) {
            inbox.notes.forEach(note -> note.read = true);
        }
    }

    public List<String> check() {
        List<String> problems = new ArrayList<>();
        inboxes.forEach((owner, inbox) -> {
            synchronized (inbox) {
                if (inbox.notes.size() > KEEP) {
                    problems.add("@" + owner + " keeps " + inbox.notes.size() + " notifications, above " + KEEP);
                }
                Set<String> unreadGroups = new HashSet<>();
                int remembered = 0;
                for (Note note : inbox.notes) {
                    if (note.type.once()) {
                        remembered += note.actors.size();
                    }
                    if (note.actors.isEmpty()) {
                        problems.add("@" + owner + " has notification " + note.id + " with no one in it");
                    }
                    if (note.type.grouped() && !note.read && !unreadGroups.add(note.type + ":" + note.postId)) {
                        problems.add("@" + owner + " has two unread " + note.type + " groups for " + note.postId);
                    }
                    if (note.type.once() && !note.read) {
                        for (String actor : note.actors) {
                            if (!inbox.delivered.contains(key(note.type, note.postId, actor))) {
                                problems.add("@" + owner + " shows " + note.type + " by @" + actor + " without recording it");
                            }
                        }
                    }
                }
                if (inbox.delivered.size() != remembered) {
                    problems.add("@" + owner + " remembers " + inbox.delivered.size() + " deliveries for " + remembered
                            + " people in kept notifications");
                }
            }
        });
        return problems;
    }

    // ---- internals -------------------------------------------------------------------------------------------------

    private void mention(Post post, Set<String> handles, String alreadyToldByReply) {
        for (String handle : handles) {
            if (!handle.equals(alreadyToldByReply) && visibility.canSee(handle, post)) {
                deliver(handle, NotificationType.MENTION, post.id(), post.author());
            }
        }
    }

    private void deliver(String recipient, NotificationType type, Long postId, String actor) {
        if (recipient.equals(actor) || graph.blockedEitherWay(recipient, actor) || graph.muted(recipient, actor)) {
            return;
        }
        Inbox inbox = inbox(recipient);
        Instant now = clock.instant();
        synchronized (inbox) {
            if (type.once() && !inbox.delivered.add(key(type, postId, actor))) {
                return;
            }
            if (type.grouped()) {
                Note group = unreadGroup(inbox, type, postId);
                if (group != null) {
                    inbox.notes.remove(group);
                    group.actors.addFirst(actor);
                    group.at = now;
                    inbox.notes.addFirst(group);
                    return;
                }
            }
            Note note = new Note(ids.incrementAndGet(), type, postId, now);
            note.actors.add(actor);
            inbox.notes.addFirst(note);
            while (inbox.notes.size() > KEEP) {
                forget(inbox, inbox.notes.removeLast());
            }
        }
    }

    private void retract(String recipient, NotificationType type, Long postId, String actor) {
        Inbox inbox = inbox(recipient);
        synchronized (inbox) {
            Note group = unreadGroup(inbox, type, postId);
            if (group == null || !group.actors.remove(actor)) {
                return;
            }
            inbox.delivered.remove(key(type, postId, actor));
            if (group.actors.isEmpty()) {
                inbox.notes.remove(group);
            }
        }
    }

    /**
     * Drops a trimmed notification's dedupe keys, so the delivered set stays as small as the inbox. An actor sits in
     * at most one notification per type and post (the key stops a second), so no other notification needs them.
     */
    private static void forget(Inbox inbox, Note dropped) {
        if (dropped.type.once()) {
            dropped.actors.forEach(actor -> inbox.delivered.remove(key(dropped.type, dropped.postId, actor)));
        }
    }

    private static Note unreadGroup(Inbox inbox, NotificationType type, Long postId) {
        for (Note note : inbox.notes) {
            if (!note.read && note.type == type && Objects.equals(note.postId, postId)) {
                return note;
            }
        }
        return null;
    }

    private List<Snapshot> snapshot(String user) {
        Inbox inbox = inbox(user);
        synchronized (inbox) {
            List<Snapshot> copies = new ArrayList<>(inbox.notes.size());
            for (Note note : inbox.notes) {
                copies.add(new Snapshot(note.id, note.type, note.postId, List.copyOf(note.actors), note.at, note.read));
            }
            return copies;
        }
    }

    private Notification render(String me, Snapshot note) {
        List<String> actors = note.actors().stream()
                .filter(actor -> !graph.blockedEitherWay(me, actor) && !graph.muted(me, actor))
                .toList();
        if (actors.isEmpty()) {
            return null;
        }
        Post post = note.postId() == null ? null : store.get(note.postId());
        if (note.postId() != null && (post == null || !visibility.canSee(me, post))) {
            return null;
        }
        return new Notification(note.id(), note.type(), note.postId(), actors, describe(note.type(), actors, post),
                note.read(), note.at());
    }

    private static String describe(NotificationType type, List<String> actors, Post post) {
        String who = names(actors);
        return switch (type) {
            case FOLLOW -> who + " followed you";
            case FOLLOW_REQUEST -> who + " asked to follow you";
            case FOLLOW_ACCEPTED -> who + " accepted your follow request";
            case LIKE -> who + " liked your post \"" + TextParser.snippet(post.text(), SNIPPET) + "\"";
            case REPOST -> who + " reposted your post \"" + TextParser.snippet(post.text(), SNIPPET) + "\"";
            case REPLY -> who + " replied: \"" + TextParser.snippet(post.text(), SNIPPET) + "\"";
            case MENTION -> who + " mentioned you: \"" + TextParser.snippet(post.text(), SNIPPET) + "\"";
        };
    }

    private static String names(List<String> actors) {
        List<String> tagged = actors.stream().map(actor -> "@" + actor).toList();
        return switch (tagged.size()) {
            case 1 -> tagged.get(0);
            case 2 -> tagged.get(0) + " and " + tagged.get(1);
            case 3 -> tagged.get(0) + ", " + tagged.get(1) + " and " + tagged.get(2);
            default -> tagged.get(0) + ", " + tagged.get(1) + " and " + (tagged.size() - 2) + " others";
        };
    }

    private static String key(NotificationType type, Long postId, String actor) {
        return type + ":" + postId + ":" + actor;
    }

    private Inbox inbox(String user) {
        return inboxes.computeIfAbsent(user, u -> new Inbox());
    }
}
