package com.lld.socialmedia;

import com.lld.socialmedia.post.Audience;
import com.lld.socialmedia.post.Draft;
import com.lld.socialmedia.post.Post;
import com.lld.socialmedia.support.TestPlatform;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;

class PrivacyTest {

    private final TestPlatform t = new TestPlatform();

    @Test
    @DisplayName("A private account's posts reach only approved followers, and its profile tells everyone else it is protected")
    void privateAccountsShowOnlyToApprovedFollowers() {
        // Given
        t.users("ann", "bob");
        t.p.graph.setPrivate("ann", true);
        t.follow("bob", "ann");
        Post post = t.post("ann", "Family photos");

        // When
        List<String> feedWhilePending = t.latest("bob");
        Throwable viewWhilePending = catchThrowable(() -> t.p.posts.view("bob", post.id()));
        Throwable profileWhilePending = catchThrowable(() -> t.p.feed.profile("bob", "ann", null, 10));
        t.p.graph.approve("ann", "bob");

        // Then
        assertThat(feedWhilePending).isEmpty();
        assertThat(viewWhilePending).isInstanceOf(SocialException.class).hasMessage("This post is unavailable");
        assertThat(profileWhilePending).hasMessage("@ann's posts are protected");
        assertThat(t.latest("bob")).containsExactly("ann: Family photos");
        assertThat(TestPlatform.render(t.p.feed.profile("bob", "ann", null, 10).items()))
                .containsExactly("ann: Family photos");
    }

    @Test
    @DisplayName("Followers-only posts reach followers, and unfollowing hides them again, old posts included")
    void followersOnlyPostsFollowTheGraph() {
        // Given
        t.users("ann", "bob", "cal");
        t.follow("bob", "ann");
        Post post = t.post(Draft.of("ann", "Followers only").withAudience(Audience.FOLLOWERS));

        // When
        List<String> followerFeed = t.latest("bob");
        Throwable strangerView = catchThrowable(() -> t.p.posts.view("cal", post.id()));
        t.p.graph.unfollow("bob", "ann");
        Throwable formerFollowerView = catchThrowable(() -> t.p.posts.view("bob", post.id()));

        // Then
        assertThat(followerFeed).containsExactly("ann: Followers only");
        assertThat(strangerView).isInstanceOf(SocialException.class).hasMessage("This post is unavailable");
        assertThat(formerFollowerView).hasMessage("This post is unavailable");
        assertThat(t.latest("bob")).isEmpty();
        assertThat(t.p.feed.profile("cal", "ann", null, 10).items()).isEmpty();
    }

    @Test
    @DisplayName("Close-friends posts go only to close friends and follow the list as it is when read: removing a friend hides what they saw before")
    void closeFriendsPostsFollowTheList() {
        // Given
        t.users("ann", "bob", "cal");
        t.follow("bob", "ann");
        t.follow("cal", "ann");
        t.p.graph.addCloseFriend("ann", "bob");
        Post post = t.post(Draft.of("ann", "Inner circle news").withAudience(Audience.CLOSE_FRIENDS));

        // When
        List<String> friendFeed = t.latest("bob");
        int otherTimeline = t.p.feed.timelineSize("cal");
        Throwable otherView = catchThrowable(() -> t.p.posts.view("cal", post.id()));
        t.p.graph.removeCloseFriend("ann", "bob");

        // Then
        assertThat(friendFeed).containsExactly("ann: Inner circle news");
        assertThat(otherTimeline).isZero();
        assertThat(otherView).isInstanceOf(SocialException.class).hasMessage("This post is unavailable");
        assertThat(t.latest("bob")).isEmpty();
        assertThatThrownBy(() -> t.p.posts.view("bob", post.id())).hasMessage("This post is unavailable");
    }

    @Test
    @DisplayName("A blocked user sees none of the blocker's posts, not even through someone else's repost, and the profile says why")
    void blocksHideEverythingBothWays() {
        // Given
        t.users("ann", "cal", "dee");
        Post post = t.post("ann", "Public thoughts");
        t.p.posts.repost("dee", post.id());
        t.follow("cal", "dee");
        List<String> beforeBlock = t.latest("cal");

        // When
        t.p.graph.block("ann", "cal");

        // Then
        assertThat(beforeBlock).containsExactly("ann: Public thoughts [reposted by dee]");
        assertThat(t.latest("cal")).isEmpty();
        assertThatThrownBy(() -> t.p.posts.view("cal", post.id()))
                .isInstanceOf(SocialException.class)
                .hasMessage("This post is unavailable");
        assertThatThrownBy(() -> t.p.posts.repost("cal", post.id())).hasMessage("This post is unavailable");
        assertThatThrownBy(() -> t.p.feed.profile("cal", "ann", null, 10)).hasMessage("@ann has blocked you");
        assertThatThrownBy(() -> t.p.feed.profile("ann", "cal", null, 10)).hasMessage("You blocked @cal");
        assertThat(t.latest("dee")).containsExactly("ann: Public thoughts [reposted by dee]");
    }

    @Test
    @DisplayName("A public reply in a followers-only conversation is seen only by those who may see its root, even after the root is deleted")
    void repliesInheritTheRootsAudience() {
        // Given
        t.users("ann", "bob", "cal");
        t.follow("bob", "ann");
        t.follow("cal", "bob");
        Post root = t.post(Draft.of("ann", "Moving house next week").withAudience(Audience.FOLLOWERS));
        Post reply = t.reply("bob", root, "Need a hand with boxes?");

        // When
        Throwable beforeDeletion = catchThrowable(() -> t.p.posts.view("cal", reply.id()));
        t.p.posts.delete("ann", root.id());
        Throwable afterDeletion = catchThrowable(() -> t.p.posts.view("cal", reply.id()));

        // Then
        assertThat(beforeDeletion).isInstanceOf(SocialException.class).hasMessage("This post is unavailable");
        assertThat(afterDeletion).hasMessage("This post is unavailable");
        assertThat(t.p.posts.thread("cal", reply.id())).isEmpty();
        assertThat(t.p.posts.view("bob", reply.id()).text()).isEqualTo("Need a hand with boxes?");
    }

    @Test
    @DisplayName("Going private hides the account's posts from non-followers at once, reposts included, while followers keep seeing them")
    void goingPrivateHidesPostsAtOnce() {
        // Given
        t.users("ann", "bob", "cal", "dee");
        t.follow("bob", "ann");
        Post post = t.post("ann", "Open letter");
        t.p.posts.repost("dee", post.id());
        t.follow("cal", "dee");
        List<String> beforeSwitch = t.latest("cal");

        // When
        t.p.graph.setPrivate("ann", true);

        // Then
        assertThat(beforeSwitch).containsExactly("ann: Open letter [reposted by dee]");
        assertThat(t.latest("cal")).isEmpty();
        assertThatThrownBy(() -> t.p.posts.view("cal", post.id())).hasMessage("This post is unavailable");
        assertThat(t.latest("bob")).containsExactly("ann: Open letter");
    }

    @Test
    @DisplayName("An old mention no longer shows the post once its reader may not see it, not even its edited text")
    void oldNotificationsFollowTheGraph() {
        // Given
        t.users("ann", "bob");
        Post post = t.post("ann", "Lunch, @bob?");
        List<String> whilePublic = t.inbox("bob");

        // When
        t.p.graph.setPrivate("ann", true);
        t.p.posts.edit("ann", post.id(), "Lunch at my new address, @bob?");

        // Then
        assertThat(whilePublic).containsExactly("@ann mentioned you: \"Lunch, @bob?\"");
        assertThat(t.inbox("bob")).isEmpty();
        assertThat(t.p.notifications.unreadCount("bob")).isZero();
    }

    @Test
    @DisplayName("Trying to edit or delete a hidden post does not say who wrote it")
    void editAndDeleteDoNotNameAHiddenAuthor() {
        // Given
        t.users("ann", "eve");
        t.p.graph.setPrivate("ann", true);
        Post post = t.post("ann", "Family photos");

        // When / Then
        assertThatThrownBy(() -> t.p.posts.edit("eve", post.id(), "Mine now")).hasMessage("This post is unavailable");
        assertThatThrownBy(() -> t.p.posts.delete("eve", post.id())).hasMessage("This post is unavailable");
    }
}
