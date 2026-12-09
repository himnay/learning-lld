package com.lld.socialmedia;

import com.lld.socialmedia.feed.FeedPage;
import com.lld.socialmedia.post.Post;
import com.lld.socialmedia.support.TestPlatform;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

class RankingTest {

    private final TestPlatform t = new TestPlatform();

    @Test
    @DisplayName("The top feed weighs engagement against age: an hour-old post with three likes beats a fresh post with none")
    void engagementOutweighsALittleFreshness() {
        // Given
        t.users("ann", "bob", "cal", "dee", "eve", "fay");
        t.follow("bob", "ann", "cal");
        Post older = t.post("ann", "Hour-old and liked");
        for (String fan : List.of("dee", "eve", "fay")) {
            t.p.posts.like(fan, older.id());
        }
        t.tick(Duration.ofHours(1));
        t.post("cal", "Fresh and quiet");

        // When
        List<String> top = t.top("bob");
        List<String> latest = t.latest("bob");

        // Then
        assertThat(top).containsExactly("ann: Hour-old and liked", "cal: Fresh and quiet");
        assertThat(latest).containsExactly("cal: Fresh and quiet", "ann: Hour-old and liked");
    }

    @Test
    @DisplayName("Affinity lifts authors the reader engages with: after three likes, a friend's quiet post outranks a newer quiet post")
    void affinityLiftsCloseAuthors() {
        // Given
        t.users("bob", "dee", "eve");
        t.follow("bob", "dee", "eve");
        for (int i = 1; i <= 3; i++) {
            Post old = t.post("dee", "Old " + i);
            t.p.posts.like("bob", old.id());
            t.p.posts.delete("dee", old.id());
        }
        t.tick(Duration.ofHours(1));
        t.post("dee", "Quiet from a friend");
        t.tick(Duration.ofMinutes(10));
        t.post("eve", "Quiet from someone else");

        // When
        List<String> top = t.top("bob");

        // Then
        assertThat(t.p.feed.affinity("bob", "dee")).isEqualTo(3);
        assertThat(top).containsExactly("dee: Quiet from a friend", "eve: Quiet from someone else");
    }

    @Test
    @DisplayName("The diversity pass never puts two posts by one author side by side while another author is still waiting")
    void diversitySpreadsAuthors() {
        // Given
        t.users("ann", "bob", "cal", "dee", "eve", "fay");
        t.follow("bob", "ann", "cal");
        Post one = t.post("ann", "Ann one");
        Post two = t.post("ann", "Ann two");
        Post three = t.post("ann", "Ann three");
        t.post("cal", "Cal one");
        List.of("dee", "eve", "fay").forEach(fan -> t.p.posts.like(fan, one.id()));
        List.of("dee", "eve").forEach(fan -> t.p.posts.like(fan, two.id()));
        t.p.posts.like("dee", three.id());

        // When
        List<String> top = t.top("bob");

        // Then
        assertThat(top).containsExactly("ann: Ann one", "cal: Cal one", "ann: Ann two", "ann: Ann three");
    }

    @Test
    @DisplayName("A top session freezes its order: likes and posts that arrive while the reader scrolls neither reorder nor repeat later pages")
    void sessionsFreezeTheirOrder() {
        // Given
        t.users("ann", "bob", "cal", "dee", "eve", "fay", "gus", "hal", "ivy", "jay");
        t.follow("bob", "ann", "cal", "dee");
        Post alpha = t.post("ann", "Alpha");
        Post charlie = t.post("cal", "Charlie");
        Post delta = t.post("dee", "Delta");
        List.of("eve", "fay", "gus").forEach(fan -> t.p.posts.like(fan, alpha.id()));
        List.of("eve", "fay").forEach(fan -> t.p.posts.like(fan, charlie.id()));
        t.p.posts.like("eve", delta.id());
        FeedPage first = t.p.feed.top("bob", null, 1);

        // When
        List.of("hal", "ivy", "jay").forEach(fan -> t.p.posts.like(fan, delta.id()));
        t.post("ann", "Echo, posted mid-scroll");
        FeedPage second = t.p.feed.top("bob", first.nextCursor(), 1);
        FeedPage third = t.p.feed.top("bob", second.nextCursor(), 1);
        List<String> refreshed = t.top("bob");

        // Then
        assertThat(TestPlatform.render(first.items())).containsExactly("ann: Alpha");
        assertThat(TestPlatform.render(second.items())).containsExactly("cal: Charlie");
        assertThat(TestPlatform.render(third.items())).containsExactly("dee: Delta");
        assertThat(third.items().get(0).post().likes()).isEqualTo(4);
        assertThat(third.hasMore()).isFalse();
        assertThat(refreshed).containsExactly("dee: Delta", "ann: Alpha", "cal: Charlie", "ann: Echo, posted mid-scroll");
    }

    @Test
    @DisplayName("A top session expires after 10 minutes, and its cursor works only for the reader who opened it")
    void sessionsExpireAndBelongToTheirReader() {
        // Given
        t.users("ann", "bob", "cal");
        t.follow("bob", "ann");
        t.follow("cal", "ann");
        t.post("ann", "One");
        t.post("ann", "Two");
        FeedPage first = t.p.feed.top("bob", null, 1);

        // When
        Throwable someoneElse = catchThrowable(() -> t.p.feed.top("cal", first.nextCursor(), 1));
        t.tick(Duration.ofMinutes(9).plusSeconds(59));
        FeedPage beforeExpiry = t.p.feed.top("bob", first.nextCursor(), 1);
        t.tick(Duration.ofSeconds(1));
        Throwable expired = catchThrowable(() -> t.p.feed.top("bob", first.nextCursor(), 1));

        // Then
        assertThat(someoneElse).isInstanceOf(SocialException.class).hasMessage("This cursor is not valid");
        assertThat(beforeExpiry.items()).hasSize(1);
        assertThat(expired).hasMessage("This feed has expired: refresh to see the latest posts");
    }

    @Test
    @DisplayName("A post deleted after its session opened is skipped on later pages, which fill up from the entries after it")
    void deletedPostsAreSkippedInSessions() {
        // Given
        t.users("ann", "bob", "cal");
        t.follow("bob", "ann", "cal");
        t.post("ann", "One");
        Post two = t.post("cal", "Two");
        t.post("ann", "Three");
        FeedPage first = t.p.feed.top("bob", null, 1);

        // When
        t.p.posts.delete("cal", two.id());
        FeedPage second = t.p.feed.top("bob", first.nextCursor(), 1);

        // Then
        assertThat(TestPlatform.render(first.items())).containsExactly("ann: Three");
        assertThat(TestPlatform.render(second.items())).containsExactly("ann: One");
        assertThat(second.hasMore()).isFalse();
    }
}
