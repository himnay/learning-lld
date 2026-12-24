package com.lld.socialmedia;

import com.lld.socialmedia.feed.FeedPage;
import com.lld.socialmedia.post.Post;
import com.lld.socialmedia.support.TestPlatform;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class FeedTest {

    @Test
    @DisplayName("A post by an ordinary account is pushed to every follower in batches of two, and never into its author's own timeline")
    void ordinaryPostsArePushedInBatches() {
        // Given
        TestPlatform t = TestPlatform.deferred();
        t.users("ann", "bob", "cal", "dee");
        t.follow("bob", "ann");
        t.follow("cal", "ann");
        t.follow("dee", "ann");
        t.post("ann", "Hello followers");

        // When
        int queuedAfterPosting = t.queue.pending();
        t.queue.runNext();
        int queuedAfterPlanning = t.queue.pending();
        t.queue.runAll();

        // Then
        assertThat(queuedAfterPosting).isEqualTo(1);
        assertThat(queuedAfterPlanning).isEqualTo(2);
        assertThat(t.p.feed.timelineWrites()).isEqualTo(3);
        assertThat(List.of("bob", "cal", "dee")).allSatisfy(f -> assertThat(t.p.feed.timelineSize(f)).isEqualTo(1));
        assertThat(t.p.feed.timelineSize("ann")).isZero();
        assertThat(t.latest("dee")).containsExactly("ann: Hello followers");
        t.assertConsistent();
    }

    @Test
    @DisplayName("While a fan-out is still queued, the author already sees their own post, and followers see it once the fan-out runs")
    void authorsReadTheirOwnWrites() {
        // Given
        TestPlatform t = TestPlatform.deferred();
        t.users("ann", "bob");
        t.follow("bob", "ann");
        t.post("ann", "Fresh off the press");

        // When
        List<String> authorBefore = t.latest("ann");
        List<String> followerBefore = t.latest("bob");
        t.queue.runAll();
        List<String> followerAfter = t.latest("bob");

        // Then
        assertThat(authorBefore).containsExactly("ann: Fresh off the press");
        assertThat(followerBefore).isEmpty();
        assertThat(followerAfter).containsExactly("ann: Fresh off the press");
    }

    @Test
    @DisplayName("A celebrity's post is written once, to the author's outbox, and merged into each follower's feed when they read")
    void celebrityPostsArePulled() {
        // Given
        TestPlatform t = new TestPlatform();
        t.users("ann", "bob", "cal", "dee", "eve", "fay");
        for (String follower : List.of("bob", "cal", "dee", "eve")) {
            t.follow(follower, "ann");
        }
        t.follow("bob", "fay");
        t.post("fay", "Ordinary post");
        long writesBefore = t.p.feed.timelineWrites();

        // When
        Post star = t.post("ann", "Celebrity post");

        // Then
        assertThat(t.p.graph.isCelebrity("ann")).isTrue();
        assertThat(star.pulled()).isTrue();
        assertThat(t.p.feed.timelineWrites()).isEqualTo(writesBefore);
        assertThat(t.p.feed.timelineSize("cal")).isZero();
        assertThat(t.latest("cal")).containsExactly("ann: Celebrity post");
        assertThat(t.latest("bob")).containsExactly("ann: Celebrity post", "fay: Ordinary post");
        assertThat(t.latest("fay")).containsExactly("fay: Ordinary post");
        t.assertConsistent();
    }

    @Test
    @DisplayName("Posts survive their author becoming a celebrity and ordinary again, because each post records how it was distributed")
    void postsSurviveCelebrityTransitions() {
        // Given
        TestPlatform t = new TestPlatform();
        t.users("ann", "bob", "cal", "dee", "eve");
        t.follow("bob", "ann");
        t.follow("cal", "ann");
        t.follow("dee", "ann");
        Post before = t.post("ann", "Before fame");
        t.follow("eve", "ann");
        Post during = t.post("ann", "While famous");
        t.p.graph.unfollow("eve", "ann");
        t.p.graph.unfollow("dee", "ann");
        t.p.graph.unfollow("cal", "ann");

        // When
        Post after = t.post("ann", "Ordinary again");

        // Then
        assertThat(List.of(before.pulled(), during.pulled(), after.pulled())).containsExactly(false, true, false);
        assertThat(t.p.graph.isCelebrity("ann")).isFalse();
        assertThat(t.latest("bob")).containsExactly("ann: Ordinary again", "ann: While famous", "ann: Before fame");
        assertThat(t.p.feed.timelineSize("bob")).isEqualTo(2);
        t.assertConsistent();
    }

    @Test
    @DisplayName("Followers inactive for 30 days are skipped by fan-out, and their timeline is rebuilt by a k-way merge when they return")
    void inactiveFollowersAreRebuiltOnReturn() {
        // Given
        TestPlatform t = new TestPlatform();
        t.users("ann", "bob", "cal");
        t.follow("bob", "ann", "cal");
        t.post("ann", "Before the break");
        t.tick(Duration.ofDays(31));
        t.post("ann", "Missed one");
        t.post("cal", "Missed two");
        boolean staleWhileAway = t.p.feed.timelineStale("bob");
        int sizeWhileAway = t.p.feed.timelineSize("bob");

        // When
        List<String> onReturn = t.latest("bob");
        t.post("cal", "Back to normal");
        List<String> nextRead = t.latest("bob");

        // Then
        assertThat(staleWhileAway).isTrue();
        assertThat(sizeWhileAway).isEqualTo(1);
        assertThat(onReturn).containsExactly("cal: Missed two", "ann: Missed one", "ann: Before the break");
        assertThat(nextRead).first().isEqualTo("cal: Back to normal");
        assertThat(t.p.feed.rebuilds()).isEqualTo(1);
        assertThat(t.p.feed.timelineStale("bob")).isFalse();
        assertThat(t.p.feed.timelineSize("bob")).isEqualTo(4);
    }

    @Test
    @DisplayName("Following someone copies their three newest posts into the new follower's timeline, and unfollowing takes them out again")
    void followBackfillsAndUnfollowPurges() {
        // Given
        TestPlatform t = new TestPlatform();
        t.users("ann", "bob");
        for (int i = 1; i <= 5; i++) {
            t.post("ann", "Post " + i);
        }

        // When
        t.follow("bob", "ann");
        List<String> afterFollow = t.latest("bob");
        int sizeAfterFollow = t.p.feed.timelineSize("bob");
        t.p.graph.unfollow("bob", "ann");

        // Then
        assertThat(afterFollow).containsExactly("ann: Post 5", "ann: Post 4", "ann: Post 3");
        assertThat(sizeAfterFollow).isEqualTo(3);
        assertThat(t.p.feed.timelineSize("bob")).isZero();
        assertThat(t.latest("bob")).isEmpty();
    }

    @Test
    @DisplayName("An unfollow that lands between a fan-out's planning and its delivery cannot show the post: the read-time check hides it")
    void anUnfollowRacingAFanOutIsHiddenOnRead() {
        // Given
        TestPlatform t = TestPlatform.deferred();
        t.users("ann", "bob", "cal");
        t.follow("bob", "ann");
        t.follow("cal", "ann");
        t.post("ann", "Planned for both");
        t.queue.runNext();

        // When
        t.p.graph.unfollow("bob", "ann");
        t.queue.runAll();

        // Then
        assertThat(t.p.feed.timelineSize("bob")).isEqualTo(1);
        assertThat(t.latest("bob")).isEmpty();
        assertThat(t.latest("cal")).containsExactly("ann: Planned for both");
    }

    @Test
    @DisplayName("A delivery batch run twice, as after a worker crashed before acknowledging it, leaves one entry per follower")
    void deliveryRetriesAreIdempotent() {
        // Given
        TestPlatform t = TestPlatform.deferred();
        t.users("ann", "bob", "cal");
        t.follow("bob", "ann");
        t.follow("cal", "ann");
        t.post("ann", "Delivered at least once");
        t.queue.runNext();

        // When
        t.queue.runNextTwice();

        // Then
        assertThat(t.p.feed.timelineWrites()).isEqualTo(4);
        assertThat(t.p.feed.timelineSize("bob")).isEqualTo(1);
        assertThat(t.p.feed.timelineSize("cal")).isEqualTo(1);
        assertThat(t.latest("bob")).containsExactly("ann: Delivered at least once");
    }

    @Test
    @DisplayName("A reply reaches a home feed only if the reader also follows the account replied to")
    void repliesNeedBothFollows() {
        // Given
        TestPlatform t = new TestPlatform();
        t.users("ann", "bob", "cal", "dee");
        t.follow("cal", "bob");
        t.follow("dee", "bob", "ann");
        t.follow("ann", "bob");
        Post question = t.post("ann", "Anyone up for chess?");

        // When
        t.reply("bob", question, "Count me in");

        // Then
        assertThat(t.latest("cal")).isEmpty();
        assertThat(t.latest("dee")).containsExactly("bob: Count me in", "ann: Anyone up for chess?");
        assertThat(t.latest("ann")).containsExactly("bob: Count me in", "ann: Anyone up for chess?");
    }

    @Test
    @DisplayName("A post reposted by two followed accounts appears once, credited to the newest repost")
    void repostsOfOnePostAppearOnce() {
        // Given
        TestPlatform t = new TestPlatform();
        t.users("ann", "bob", "cal", "eve");
        t.follow("eve", "bob", "cal", "ann");
        Post post = t.post("ann", "Worth sharing");
        t.p.posts.repost("bob", post.id());
        t.tick(Duration.ofMinutes(1));
        t.p.posts.repost("cal", post.id());

        // When
        List<String> feed = t.latest("eve");

        // Then
        assertThat(feed).containsExactly("ann: Worth sharing [reposted by cal]");
    }

    @Test
    @DisplayName("The latest feed pages by id, so posts arriving between pages neither shift nor repeat what comes next")
    void latestPagesAreStableUnderNewPosts() {
        // Given
        TestPlatform t = new TestPlatform();
        t.users("ann", "bob");
        t.follow("bob", "ann");
        for (int i = 1; i <= 5; i++) {
            t.post("ann", "Post " + i);
        }

        // When
        FeedPage first = t.p.feed.latest("bob", null, 2);
        t.post("ann", "Post 6");
        FeedPage second = t.p.feed.latest("bob", first.nextCursor(), 2);
        FeedPage third = t.p.feed.latest("bob", second.nextCursor(), 2);
        FeedPage fresh = t.p.feed.latest("bob", null, 2);

        // Then
        assertThat(TestPlatform.render(first.items())).containsExactly("ann: Post 5", "ann: Post 4");
        assertThat(TestPlatform.render(second.items())).containsExactly("ann: Post 3", "ann: Post 2");
        assertThat(TestPlatform.render(third.items())).containsExactly("ann: Post 1");
        assertThat(third.hasMore()).isFalse();
        assertThat(TestPlatform.render(fresh.items())).containsExactly("ann: Post 6", "ann: Post 5");
    }

    @Test
    @DisplayName("A page gives up after scanning 20 entries per item asked for and returns a cursor, so a feed full of hidden posts cannot stall a read")
    void pagesHaveAScanBudget() {
        // Given
        TestPlatform t = new TestPlatform(TestPlatform.settings().withTimelineCapacity(50));
        t.users("ann", "bob", "cal");
        t.follow("bob", "ann", "cal");
        t.post("cal", "The one visible post");
        for (int i = 1; i <= 25; i++) {
            t.post("ann", "Noise " + i);
        }
        t.p.graph.mute("bob", "ann");

        // When
        FeedPage first = t.p.feed.latest("bob", null, 1);
        FeedPage second = t.p.feed.latest("bob", first.nextCursor(), 1);

        // Then
        assertThat(first.items()).isEmpty();
        assertThat(first.hasMore()).isTrue();
        assertThat(TestPlatform.render(second.items())).containsExactly("cal: The one visible post");
        assertThat(second.hasMore()).isFalse();
    }

    @Test
    @DisplayName("The new-posts count includes only entries the reader would actually see")
    void newPostsCountOnlyVisibleEntries() {
        // Given
        TestPlatform t = new TestPlatform();
        t.users("ann", "bob", "cal", "dee", "eve");
        t.follow("bob", "ann", "cal", "dee");
        t.post("ann", "Seen already");
        long newestSeen = t.p.feed.latest("bob", null, 10).items().get(0).sortKey();
        t.p.graph.mute("bob", "dee");
        Post stranger = t.post("eve", "Not followed");

        // When
        t.post("ann", "New one");
        t.post("dee", "Muted one");
        t.reply("cal", stranger, "Reply to someone bob does not follow");
        t.post("cal", "New two");

        // Then
        assertThat(t.p.feed.newSince("bob", newestSeen)).isEqualTo(2);
    }

    @Test
    @DisplayName("A timeline keeps only its 10 newest entries, and deleted posts are skipped when read")
    void timelinesAreBoundedAndSkipDeletedPosts() {
        // Given
        TestPlatform t = new TestPlatform();
        t.users("ann", "bob");
        t.follow("bob", "ann");
        List<Post> posts = new ArrayList<>();
        for (int i = 1; i <= 12; i++) {
            posts.add(t.post("ann", "Post " + i));
        }

        // When
        t.p.posts.delete("ann", posts.get(11).id());
        List<String> feed = t.latest("bob");

        // Then
        assertThat(t.p.feed.timelineSize("bob")).isEqualTo(10);
        assertThat(feed).hasSize(9);
        assertThat(feed).first().isEqualTo("ann: Post 11");
        assertThat(feed).last().isEqualTo("ann: Post 3");
    }

    @Test
    @DisplayName("A profile lists the author's posts and reposts newest first, without their replies, and pages by id")
    void profilesListPostsAndRepostsWithoutReplies() {
        // Given
        TestPlatform t = new TestPlatform();
        t.users("ann", "bob", "cal");
        Post bobs = t.post("bob", "Bob's post");
        t.post("ann", "First");
        t.reply("ann", bobs, "A reply");
        t.p.posts.repost("ann", bobs.id());
        t.post("ann", "Second");

        // When
        FeedPage first = t.p.feed.profile("cal", "ann", null, 2);
        FeedPage second = t.p.feed.profile("cal", "ann", first.nextCursor(), 2);

        // Then
        assertThat(TestPlatform.render(first.items())).containsExactly("ann: Second", "bob: Bob's post [reposted by ann]");
        assertThat(TestPlatform.render(second.items())).containsExactly("ann: First");
        assertThat(second.hasMore()).isFalse();
    }

    @Test
    @DisplayName("Malformed cursors, cursors of the wrong kind and out-of-range page sizes are refused")
    void badCursorsAreRefused() {
        // Given
        TestPlatform t = new TestPlatform();
        t.users("ann");

        // When / Then
        assertThatThrownBy(() -> t.p.feed.latest("ann", "L12x", 10))
                .isInstanceOf(SocialException.class)
                .hasMessage("This cursor is not valid");
        assertThatThrownBy(() -> t.p.feed.latest("ann", "T1.0", 10)).hasMessage("This cursor is not valid");
        assertThatThrownBy(() -> t.p.feed.top("ann", "L5", 10)).hasMessage("This cursor is not valid");
        assertThatThrownBy(() -> t.p.feed.top("ann", "T1.-1", 10)).hasMessage("This cursor is not valid");
        assertThatThrownBy(() -> t.p.feed.profile("ann", "ann", "L1", 10)).hasMessage("This cursor is not valid");
        assertThatThrownBy(() -> t.p.feed.latest("ann", null, 0)).hasMessage("A page holds 1 to 100 posts");
        assertThatThrownBy(() -> t.p.feed.latest("ann", null, 101)).hasMessage("A page holds 1 to 100 posts");
    }

    @Test
    @DisplayName("An unfollow heard only after the user has followed again does not take the posts out of the feed")
    void aLateUnfollowKeepsThePosts() {
        // Given
        TestPlatform t = new TestPlatform();
        t.users("ann", "bob");
        t.follow("bob", "ann");
        t.post("ann", "Still here");

        // When
        t.p.feed.unfollowed("bob", "ann");

        // Then
        assertThat(t.latest("bob")).containsExactly("ann: Still here");
    }
}
