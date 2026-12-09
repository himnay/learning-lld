package com.lld.socialmedia.graph;

import com.lld.socialmedia.Listeners;
import com.lld.socialmedia.Settings;
import com.lld.socialmedia.SocialException;
import com.lld.socialmedia.user.UserService;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.NavigableSet;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentSkipListSet;
import java.util.function.Supplier;

/**
 * The directed follow graph and the relationships that gate it: follow requests for private accounts, blocks, mutes
 * and close-friends lists.
 *
 * <p><b>Atomicity.</b> A change that involves two users holds both users' locks, taken in handle order, so opposite
 * operations ({@code follow(a, b)} and {@code block(b, a)}) cannot deadlock. Inside the locks the pair is consistent:
 * a follow cannot slip in between a block's check and its removal of the edges, so a block never leaves an edge
 * behind. Counts change with their sets under the same locks, so at rest a count always equals its set's size; the
 * count exists because {@link ConcurrentSkipListSet#size()} walks the whole set.
 *
 * <p><b>Celebrities.</b> An account becomes a celebrity at {@link Settings#celebrityAt()} followers and stops being one
 * only below {@link Settings#ordinaryBelow()}. The gap (hysteresis) stops an account that hovers near the threshold
 * from flipping between push and pull with every follow.
 *
 * <p>Listeners hear about changes after the locks are released; the graph never calls out while holding a lock.
 */
public final class SocialGraph {

    private static final class Node {
        final String handle;
        final NavigableSet<String> followers = new ConcurrentSkipListSet<>();
        final NavigableSet<String> following = new ConcurrentSkipListSet<>();
        final NavigableSet<String> requestsIn = new ConcurrentSkipListSet<>();
        final Set<String> requestsOut = ConcurrentHashMap.newKeySet();
        final Set<String> blocked = ConcurrentHashMap.newKeySet();
        final Set<String> blockedBy = ConcurrentHashMap.newKeySet();
        final Set<String> muted = ConcurrentHashMap.newKeySet();
        final NavigableSet<String> closeFriends = new ConcurrentSkipListSet<>();
        volatile int followerCount;
        volatile int followingCount;
        volatile boolean isPrivate;
        volatile boolean celebrity;

        Node(String handle) {
            this.handle = handle;
        }
    }

    private final UserService users;
    private final Settings settings;
    private final Map<String, Node> nodes = new ConcurrentHashMap<>();
    private final Listeners<GraphListener> listeners = new Listeners<>();

    public SocialGraph(UserService users, Settings settings) {
        this.users = users;
        this.settings = settings;
    }

    public void addListener(GraphListener listener) {
        listeners.add(listener);
    }

    /** Graph events some listener failed on. */
    public List<String> deadLetters() {
        return listeners.deadLetters();
    }

    public FollowResult follow(String follower, String followee) {
        Node a = node(follower);
        Node b = node(followee);
        if (a == b) {
            throw new SocialException("You can't follow yourself");
        }
        FollowResult result = locked(a, b, () -> {
            if (a.blocked.contains(b.handle)) {
                throw new SocialException("You blocked @" + b.handle + ": unblock them to follow them");
            }
            if (a.blockedBy.contains(b.handle)) {
                throw new SocialException("You can't follow @" + b.handle);
            }
            if (a.following.contains(b.handle)) {
                return FollowResult.ALREADY_FOLLOWING;
            }
            if (b.isPrivate) {
                if (!b.requestsIn.add(a.handle)) {
                    return FollowResult.ALREADY_REQUESTED;
                }
                a.requestsOut.add(b.handle);
                return FollowResult.REQUESTED;
            }
            link(a, b);
            return FollowResult.FOLLOWING;
        });
        if (result == FollowResult.FOLLOWING) {
            listeners.emit(() -> "followed @" + a.handle + " -> @" + b.handle, l -> l.followed(a.handle, b.handle));
        } else if (result == FollowResult.REQUESTED) {
            listeners.emit(() -> "requested @" + a.handle + " -> @" + b.handle, l -> l.requested(a.handle, b.handle));
        }
        return result;
    }

    public void approve(String owner, String requester) {
        Node b = node(owner);
        Node a = node(requester);
        boolean approved = locked(a, b, () -> {
            if (!b.requestsIn.remove(a.handle)) {
                return false;
            }
            a.requestsOut.remove(b.handle);
            link(a, b);
            return true;
        });
        if (!approved) {
            throw new SocialException("@" + a.handle + " has not asked to follow you");
        }
        listeners.emit(() -> "accepted @" + a.handle + " -> @" + b.handle, l -> l.accepted(a.handle, b.handle));
    }

    /** Refuses a request without telling the requester. Returns false if there was no request. */
    public boolean deny(String owner, String requester) {
        return dropRequest(node(requester), node(owner));
    }

    public boolean cancelRequest(String requester, String owner) {
        return dropRequest(node(requester), node(owner));
    }

    /** Ends a follow and withdraws a pending request. Returns false if there was no follow. */
    public boolean unfollow(String follower, String followee) {
        Node a = node(follower);
        Node b = node(followee);
        boolean removed = locked(a, b, () -> {
            b.requestsIn.remove(a.handle);
            a.requestsOut.remove(b.handle);
            return unlink(a, b);
        });
        if (removed) {
            listeners.emit(() -> "unfollowed @" + a.handle + " -> @" + b.handle, l -> l.unfollowed(a.handle, b.handle));
        }
        return removed;
    }

    /** The followee ends the follow: how a private account sheds a follower without blocking them. */
    public boolean removeFollower(String owner, String follower) {
        return unfollow(follower, owner);
    }

    /**
     * Blocks {@code target}: ends follows both ways, drops requests both ways, and stops new follows both ways. Unblocking
     * later restores none of it.
     */
    public void block(String blocker, String target) {
        Node a = node(blocker);
        Node b = node(target);
        if (a == b) {
            throw new SocialException("You can't block yourself");
        }
        List<Node[]> cut = new ArrayList<>();
        boolean changed = locked(a, b, () -> {
            if (!a.blocked.add(b.handle)) {
                return false;
            }
            b.blockedBy.add(a.handle);
            if (unlink(a, b)) {
                cut.add(new Node[] {a, b});
            }
            if (unlink(b, a)) {
                cut.add(new Node[] {b, a});
            }
            a.requestsIn.remove(b.handle);
            b.requestsOut.remove(a.handle);
            b.requestsIn.remove(a.handle);
            a.requestsOut.remove(b.handle);
            return true;
        });
        for (Node[] edge : cut) {
            listeners.emit(() -> "unfollowed @" + edge[0].handle + " -> @" + edge[1].handle,
                    l -> l.unfollowed(edge[0].handle, edge[1].handle));
        }
        if (changed) {
            listeners.emit(() -> "blocked @" + a.handle + " -> @" + b.handle, l -> l.blocked(a.handle, b.handle));
        }
    }

    public boolean unblock(String blocker, String target) {
        Node a = node(blocker);
        Node b = node(target);
        return locked(a, b, () -> {
            boolean removed = a.blocked.remove(b.handle);
            b.blockedBy.remove(a.handle);
            return removed;
        });
    }

    /** Hides {@code target} from the muter's feed and notifications. The target is not told and can still follow. */
    public boolean mute(String muter, String target) {
        Node a = node(muter);
        Node b = node(target);
        if (a == b) {
            throw new SocialException("You can't mute yourself");
        }
        return a.muted.add(b.handle);
    }

    public boolean unmute(String muter, String target) {
        return node(muter).muted.remove(node(target).handle);
    }

    /** Close friends are a subset of followers: an unfollow, a removal or a block also takes a friend off the list. */
    public void addCloseFriend(String owner, String friend) {
        Node o = node(owner);
        Node f = node(friend);
        if (o == f) {
            throw new SocialException("You can't add yourself to your close friends");
        }
        locked(o, f, () -> {
            if (!o.followers.contains(f.handle)) {
                throw new SocialException("@" + f.handle + " must follow you to be a close friend");
            }
            return o.closeFriends.add(f.handle);
        });
    }

    public boolean removeCloseFriend(String owner, String friend) {
        Node o = node(owner);
        Node f = node(friend);
        return locked(o, f, () -> o.closeFriends.remove(f.handle));
    }

    /**
     * Makes an account private or public. Existing followers stay either way. Going public approves every pending
     * request: the snapshot is taken under the owner's lock together with the switch, and a follow reads the switch
     * under the same lock, so a request is either in the snapshot or never created.
     */
    public void setPrivate(String owner, boolean makePrivate) {
        Node o = node(owner);
        List<String> pending;
        synchronized (o) {
            o.isPrivate = makePrivate;
            pending = makePrivate ? List.of() : List.copyOf(o.requestsIn);
        }
        for (String requester : pending) {
            try {
                approve(o.handle, requester);
            } catch (SocialException withdrawn) {
                // The request was cancelled or denied after the snapshot: nothing to approve.
            }
        }
    }

    public boolean follows(String follower, String followee) {
        return node(follower).following.contains(node(followee).handle);
    }

    public boolean requested(String requester, String owner) {
        return node(owner).requestsIn.contains(node(requester).handle);
    }

    public boolean hasBlocked(String blocker, String target) {
        return node(blocker).blocked.contains(node(target).handle);
    }

    public boolean blockedEitherWay(String a, String b) {
        Node x = node(a);
        String other = node(b).handle;
        return x.blocked.contains(other) || x.blockedBy.contains(other);
    }

    public boolean muted(String muter, String target) {
        return node(muter).muted.contains(node(target).handle);
    }

    public boolean isCloseFriend(String owner, String friend) {
        return node(owner).closeFriends.contains(node(friend).handle);
    }

    public boolean isPrivate(String handle) {
        return node(handle).isPrivate;
    }

    public boolean isCelebrity(String handle) {
        return node(handle).celebrity;
    }

    public int followerCount(String handle) {
        return node(handle).followerCount;
    }

    public int followingCount(String handle) {
        return node(handle).followingCount;
    }

    /** A live, read-only view: iteration is weakly consistent, so a fan-out never blocks follows. */
    public Set<String> followers(String handle) {
        return Collections.unmodifiableSet(node(handle).followers);
    }

    public Set<String> following(String handle) {
        return Collections.unmodifiableSet(node(handle).following);
    }

    public Set<String> closeFriends(String owner) {
        return Collections.unmodifiableSet(node(owner).closeFriends);
    }

    public List<String> pendingRequests(String owner) {
        return List.copyOf(node(owner).requestsIn);
    }

    /**
     * One page of followers in handle order, starting after {@code after} (null for the first page). The cursor is a
     * handle, so pages stay correct while followers come and go: no one is skipped or shown twice.
     */
    public List<String> followersPage(String handle, String after, int limit) {
        if (limit < 1) {
            throw new SocialException("A page holds at least one follower");
        }
        NavigableSet<String> followers = node(handle).followers;
        NavigableSet<String> rest = after == null ? followers : followers.tailSet(users.canonical(after), false);
        return rest.stream().limit(limit).toList();
    }

    /** The graph's invariants, checked at rest. Empty when all hold. */
    public List<String> check() {
        List<String> problems = new ArrayList<>();
        for (Node n : nodes.values()) {
            String me = "@" + n.handle;
            if (n.followerCount != n.followers.size()) {
                problems.add(me + " counts " + n.followerCount + " followers but has " + n.followers.size());
            }
            if (n.followingCount != n.following.size()) {
                problems.add(me + " counts " + n.followingCount + " follows but has " + n.following.size());
            }
            for (String f : n.followers) {
                if (!node(f).following.contains(n.handle)) {
                    problems.add("@" + f + " is listed as a follower of " + me + " but does not follow them");
                }
            }
            for (String f : n.following) {
                if (!node(f).followers.contains(n.handle)) {
                    problems.add(me + " follows @" + f + " but is not among their followers");
                }
            }
            for (String b : n.blocked) {
                Node other = node(b);
                if (!other.blockedBy.contains(n.handle)) {
                    problems.add(me + " blocked @" + b + " but the block is one-sided");
                }
                if (n.following.contains(b) || other.following.contains(n.handle)) {
                    problems.add(me + " blocked @" + b + " but a follow between them remains");
                }
                if (n.requestsIn.contains(b) || other.requestsIn.contains(n.handle)) {
                    problems.add(me + " blocked @" + b + " but a request between them remains");
                }
            }
            for (String r : n.requestsIn) {
                if (!node(r).requestsOut.contains(n.handle)) {
                    problems.add("@" + r + " asked to follow " + me + " but does not know it");
                }
                if (n.followers.contains(r)) {
                    problems.add("@" + r + " both follows " + me + " and asks to");
                }
            }
            if (!n.isPrivate && !n.requestsIn.isEmpty()) {
                problems.add(me + " is public but has pending requests");
            }
            if (!n.followers.containsAll(n.closeFriends)) {
                problems.add("a close friend of " + me + " does not follow them");
            }
            if (n.celebrity && n.followerCount < settings.ordinaryBelow()) {
                problems.add(me + " is a celebrity with only " + n.followerCount + " followers");
            }
            if (!n.celebrity && n.followerCount >= settings.celebrityAt()) {
                problems.add(me + " has " + n.followerCount + " followers but is not a celebrity");
            }
        }
        return problems;
    }

    private boolean dropRequest(Node requester, Node owner) {
        return locked(requester, owner, () -> {
            boolean removed = owner.requestsIn.remove(requester.handle);
            requester.requestsOut.remove(owner.handle);
            return removed;
        });
    }

    /** Caller holds both locks. */
    private void link(Node follower, Node followee) {
        if (follower.following.add(followee.handle)) {
            follower.followingCount++;
            followee.followers.add(follower.handle);
            followee.followerCount++;
            reclassify(followee);
        }
    }

    /** Caller holds both locks. */
    private boolean unlink(Node follower, Node followee) {
        if (!follower.following.remove(followee.handle)) {
            return false;
        }
        follower.followingCount--;
        followee.followers.remove(follower.handle);
        followee.followerCount--;
        followee.closeFriends.remove(follower.handle);
        reclassify(followee);
        return true;
    }

    private void reclassify(Node node) {
        if (!node.celebrity && node.followerCount >= settings.celebrityAt()) {
            node.celebrity = true;
        } else if (node.celebrity && node.followerCount < settings.ordinaryBelow()) {
            node.celebrity = false;
        }
    }

    /** Runs {@code action} holding both nodes' locks, taken in handle order. */
    private static <T> T locked(Node a, Node b, Supplier<T> action) {
        Node first = a.handle.compareTo(b.handle) <= 0 ? a : b;
        Node second = first == a ? b : a;
        synchronized (first) {
            synchronized (second) {
                return action.get();
            }
        }
    }

    private Node node(String handle) {
        String key = users.user(handle).handle();
        return nodes.computeIfAbsent(key, Node::new);
    }
}
