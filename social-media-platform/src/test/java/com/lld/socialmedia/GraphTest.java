package com.lld.socialmedia;

import com.lld.socialmedia.graph.FollowResult;
import com.lld.socialmedia.graph.SocialGraph;
import com.lld.socialmedia.post.Post;
import com.lld.socialmedia.support.TestPlatform;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;

class GraphTest {

    private final TestPlatform t = new TestPlatform();
    private final SocialGraph graph = t.p.graph;

    @BeforeEach
    void registerUsers() {
        t.users("ann", "bob", "cal", "dee", "eve", "fay");
    }

    @Test
    @DisplayName("Following a public account takes effect at once, following again changes nothing, and nobody can follow themselves")
    void followingAPublicAccount() {
        // When
        FollowResult first = graph.follow("bob", "ann");
        FollowResult again = graph.follow("BOB", "@ann");

        // Then
        assertThat(first).isEqualTo(FollowResult.FOLLOWING);
        assertThat(again).isEqualTo(FollowResult.ALREADY_FOLLOWING);
        assertThat(graph.follows("bob", "ann")).isTrue();
        assertThat(graph.follows("ann", "bob")).isFalse();
        assertThat(graph.followerCount("ann")).isEqualTo(1);
        assertThat(graph.followingCount("bob")).isEqualTo(1);
        assertThat(t.inbox("ann")).containsExactly("@bob followed you");
        assertThatThrownBy(() -> graph.follow("ann", "ann"))
                .isInstanceOf(SocialException.class)
                .hasMessage("You can't follow yourself");
        assertThatThrownBy(() -> graph.follow("ann", "zed")).hasMessage("There is no user @zed");
        t.assertConsistent();
    }

    @Test
    @DisplayName("Following a private account waits for the owner's approval, and approving tells the requester")
    void followingAPrivateAccountNeedsApproval() {
        // Given
        graph.setPrivate("ann", true);

        // When
        FollowResult asked = graph.follow("bob", "ann");
        FollowResult askedAgain = graph.follow("bob", "ann");
        boolean followsBeforeApproval = graph.follows("bob", "ann");
        graph.approve("ann", "bob");

        // Then
        assertThat(asked).isEqualTo(FollowResult.REQUESTED);
        assertThat(askedAgain).isEqualTo(FollowResult.ALREADY_REQUESTED);
        assertThat(followsBeforeApproval).isFalse();
        assertThat(graph.follows("bob", "ann")).isTrue();
        assertThat(graph.pendingRequests("ann")).isEmpty();
        assertThat(t.inbox("ann")).containsExactly("@bob asked to follow you");
        assertThat(t.inbox("bob")).containsExactly("@ann accepted your follow request");
        t.assertConsistent();
    }

    @Test
    @DisplayName("Denied and cancelled requests leave nothing behind, and approving a request that does not exist is refused")
    void deniedAndCancelledRequestsLeaveNothing() {
        // Given
        graph.setPrivate("ann", true);
        graph.follow("bob", "ann");
        graph.follow("cal", "ann");

        // When
        boolean denied = graph.deny("ann", "bob");
        boolean deniedAgain = graph.deny("ann", "bob");
        boolean cancelled = graph.cancelRequest("cal", "ann");

        // Then
        assertThat(denied).isTrue();
        assertThat(deniedAgain).isFalse();
        assertThat(cancelled).isTrue();
        assertThat(graph.pendingRequests("ann")).isEmpty();
        assertThat(graph.requested("bob", "ann")).isFalse();
        assertThatThrownBy(() -> graph.approve("ann", "bob"))
                .isInstanceOf(SocialException.class)
                .hasMessage("@bob has not asked to follow you");
        assertThat(graph.follows("bob", "ann")).isFalse();
        t.assertConsistent();
    }

    @Test
    @DisplayName("A block ends follows both ways, drops pending requests both ways and stops new follows both ways; unblocking restores none of it")
    void blockingCutsEverything() {
        // Given
        graph.follow("bob", "ann");
        graph.setPrivate("bob", true);
        graph.follow("ann", "bob");

        // When
        graph.block("ann", "bob");
        boolean followEitherWay = graph.follows("bob", "ann") || graph.follows("ann", "bob");
        boolean requestRemains = graph.requested("ann", "bob");
        Throwable bobFollows = catchThrowable(() -> graph.follow("bob", "ann"));
        Throwable annFollows = catchThrowable(() -> graph.follow("ann", "bob"));
        boolean unblocked = graph.unblock("ann", "bob");

        // Then
        assertThat(followEitherWay).isFalse();
        assertThat(requestRemains).isFalse();
        assertThat(bobFollows).isInstanceOf(SocialException.class).hasMessage("You can't follow @ann");
        assertThat(annFollows).hasMessage("You blocked @bob: unblock them to follow them");
        assertThat(unblocked).isTrue();
        assertThat(graph.follows("bob", "ann")).isFalse();
        assertThat(graph.follow("bob", "ann")).isEqualTo(FollowResult.FOLLOWING);
        t.assertConsistent();
    }

    @Test
    @DisplayName("A private account can remove a follower without blocking them: the follow ends quietly and the former follower may ask again")
    void removingAFollowerIsASoftBlock() {
        // Given
        graph.setPrivate("ann", true);
        graph.follow("bob", "ann");
        graph.approve("ann", "bob");
        Post post = t.post("ann", "Followers only, by account");

        // When
        boolean removed = graph.removeFollower("ann", "bob");
        boolean removedAgain = graph.removeFollower("ann", "bob");
        Throwable view = catchThrowable(() -> t.p.posts.view("bob", post.id()));
        FollowResult askAgain = graph.follow("bob", "ann");

        // Then
        assertThat(removed).isTrue();
        assertThat(removedAgain).isFalse();
        assertThat(view).isInstanceOf(SocialException.class).hasMessage("This post is unavailable");
        assertThat(graph.hasBlocked("ann", "bob")).isFalse();
        assertThat(askAgain).isEqualTo(FollowResult.REQUESTED);
        t.assertConsistent();
    }

    @Test
    @DisplayName("Close friends must be followers and leave the list when they stop following; following again does not restore them")
    void closeFriendsAreFollowers() {
        // Given
        graph.follow("bob", "ann");

        // When
        Throwable notAFollower = catchThrowable(() -> graph.addCloseFriend("ann", "cal"));
        graph.addCloseFriend("ann", "bob");
        boolean listedWhileFollowing = graph.isCloseFriend("ann", "bob");
        graph.unfollow("bob", "ann");
        graph.follow("bob", "ann");

        // Then
        assertThat(notAFollower).isInstanceOf(SocialException.class)
                .hasMessage("@cal must follow you to be a close friend");
        assertThat(listedWhileFollowing).isTrue();
        assertThat(graph.isCloseFriend("ann", "bob")).isFalse();
        assertThat(graph.closeFriends("ann")).isEmpty();
        t.assertConsistent();
    }

    @Test
    @DisplayName("An account becomes a celebrity at 4 followers and stays one until it falls below 2, so it does not flip with every follow")
    void celebrityStatusHasHysteresis() {
        // Given
        List<Boolean> status = new ArrayList<>();

        // When
        for (String follower : List.of("bob", "cal", "dee", "eve")) {
            graph.follow(follower, "ann");
            status.add(graph.isCelebrity("ann"));
        }
        for (String follower : List.of("eve", "dee", "cal")) {
            graph.unfollow(follower, "ann");
            status.add(graph.isCelebrity("ann"));
        }
        for (String follower : List.of("cal", "dee")) {
            graph.follow(follower, "ann");
            status.add(graph.isCelebrity("ann"));
        }

        // Then
        //                       followers: 1      2      3      4     3     2     1      2      3
        assertThat(status).containsExactly(false, false, false, true, true, true, false, false, false);
        t.assertConsistent();
    }

    @Test
    @DisplayName("Going public approves every pending request and tells each requester; existing followers stay")
    void goingPublicApprovesPendingRequests() {
        // Given
        graph.follow("dee", "ann");
        graph.setPrivate("ann", true);
        graph.follow("bob", "ann");
        graph.follow("cal", "ann");

        // When
        graph.setPrivate("ann", false);

        // Then
        assertThat(graph.isPrivate("ann")).isFalse();
        assertThat(graph.followers("ann")).containsExactly("bob", "cal", "dee");
        assertThat(graph.pendingRequests("ann")).isEmpty();
        assertThat(t.inbox("bob")).containsExactly("@ann accepted your follow request");
        assertThat(t.inbox("cal")).containsExactly("@ann accepted your follow request");
        t.assertConsistent();
    }

    @Test
    @DisplayName("Followers are paged by handle, so followers who come and go between pages are neither skipped nor shown twice")
    void followersArePagedByHandle() {
        // Given
        for (String follower : List.of("bob", "cal", "eve", "fay")) {
            graph.follow(follower, "ann");
        }

        // When
        List<String> first = graph.followersPage("ann", null, 2);
        graph.follow("dee", "ann");
        graph.unfollow("bob", "ann");
        List<String> second = graph.followersPage("ann", first.get(1), 2);
        List<String> third = graph.followersPage("ann", second.get(1), 2);

        // Then
        assertThat(first).containsExactly("bob", "cal");
        assertThat(second).containsExactly("dee", "eve");
        assertThat(third).containsExactly("fay");
    }

    @Test
    @DisplayName("A mute is silent and one-way: the muted account still follows and is followed, but drops out of the muter's feed and notifications")
    void mutingIsSilent() {
        // Given
        t.follow("ann", "bob");
        t.follow("bob", "ann");
        t.post("bob", "Morning run done");

        // When
        boolean muted = graph.mute("ann", "bob");
        boolean mutedAgain = graph.mute("ann", "bob");
        t.post("bob", "Second run done");
        Post coffee = t.post("ann", "Coffee time");
        t.p.posts.like("bob", coffee.id());
        List<String> annWhileMuted = t.latest("ann");
        List<String> inboxWhileMuted = t.inbox("ann");
        graph.unmute("ann", "bob");

        // Then
        assertThat(muted).isTrue();
        assertThat(mutedAgain).isFalse();
        assertThat(graph.follows("ann", "bob")).isTrue();
        assertThat(graph.follows("bob", "ann")).isTrue();
        assertThat(annWhileMuted).containsExactly("ann: Coffee time");
        assertThat(inboxWhileMuted).isEmpty();
        assertThat(t.latest("bob")).containsExactly("ann: Coffee time", "bob: Second run done", "bob: Morning run done");
        assertThat(t.latest("ann")).containsExactly("ann: Coffee time", "bob: Second run done", "bob: Morning run done");
        assertThat(t.inbox("ann")).containsExactly("@bob followed you");
    }
}
