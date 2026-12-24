package com.lld.socialmedia;

import com.lld.socialmedia.post.Audience;
import com.lld.socialmedia.post.Draft;
import com.lld.socialmedia.post.Post;
import com.lld.socialmedia.post.PostListener;
import com.lld.socialmedia.post.ReplyPolicy;
import com.lld.socialmedia.post.ThreadLine;
import com.lld.socialmedia.support.TestPlatform;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;

class PostTest {

    private final TestPlatform t = new TestPlatform();

    @Test
    @DisplayName("A retried post with the same idempotency key returns the first post and fans out once; the same key with other text is refused")
    void idempotencyKeysDeduplicateRetries() {
        // Given
        t.users("ann", "bob", "cal");
        t.follow("bob", "ann");
        t.follow("cal", "ann");
        Draft draft = Draft.of("ann", "Launch day!").withKey("req-1");

        // When
        Post first = t.post(draft);
        Post retry = t.post(draft);
        Throwable reused = catchThrowable(() -> t.post(Draft.of("ann", "Launch week!").withKey("req-1")));
        t.tick(Duration.ofHours(24).plusSeconds(1));
        Post afterExpiry = t.post(draft);

        // Then
        assertThat(retry.id()).isEqualTo(first.id());
        assertThat(reused).isInstanceOf(SocialException.class)
                .hasMessage("The key req-1 was already used for a different post");
        assertThat(afterExpiry.id()).isNotEqualTo(first.id());
        assertThat(t.p.store.outbox("ann")).hasSize(2);
        assertThat(t.p.feed.timelineWrites()).isEqualTo(4);
    }

    @Test
    @DisplayName("Posting faster than the allowance is refused with the wait, the allowance refills one post per interval, and retries cost nothing")
    void postsAreRateLimited() {
        // Given
        TestPlatform limited = new TestPlatform(TestPlatform.settings().withPostRate(3, Duration.ofSeconds(10)));
        limited.users("ann");
        Post keyed = limited.post(Draft.of("ann", "One").withKey("k1"));
        limited.post("ann", "Two");
        limited.post("ann", "Three");

        // When
        Throwable fourth = catchThrowable(() -> limited.post("ann", "Four"));
        Post retried = limited.post(Draft.of("ann", "One").withKey("k1"));
        limited.tick(Duration.ofSeconds(4));
        Throwable stillEarly = catchThrowable(() -> limited.post("ann", "Four"));
        limited.tick(Duration.ofSeconds(6));
        Post allowed = limited.post("ann", "Four");
        Throwable rightAfter = catchThrowable(() -> limited.post("ann", "Five"));

        // Then
        assertThat(fourth).isInstanceOf(SocialException.class)
                .hasMessage("You are posting too fast: try again in 10 s");
        assertThat(retried.id()).isEqualTo(keyed.id());
        assertThat(stillEarly).hasMessage("You are posting too fast: try again in 6 s");
        assertThat(allowed.text()).isEqualTo("Four");
        assertThat(rightAfter).hasMessage("You are posting too fast: try again in 10 s");
    }

    @Test
    @DisplayName("Reposting a repost reposts the original, reposting twice returns the first repost, and undoing works once")
    void repostsPointAtTheOriginal() {
        // Given
        t.users("ann", "bob", "cal");
        Post original = t.post("ann", "Big news");
        Post bobs = t.p.posts.repost("bob", original.id());

        // When
        Post cals = t.p.posts.repost("cal", bobs.id());
        Post calsAgain = t.p.posts.repost("cal", original.id());
        int countWithBoth = original.repostCount();
        boolean undone = t.p.posts.undoRepost("cal", original.id());
        boolean undoneAgain = t.p.posts.undoRepost("cal", original.id());

        // Then
        assertThat(cals.repostOf()).isEqualTo(original.id());
        assertThat(calsAgain.id()).isEqualTo(cals.id());
        assertThat(countWithBoth).isEqualTo(2);
        assertThat(undone).isTrue();
        assertThat(undoneAgain).isFalse();
        assertThat(original.repostCount()).isEqualTo(1);
        assertThat(cals.deleted()).isTrue();
        assertThat(t.inbox("ann")).containsExactly("@bob reposted your post \"Big news\"");
        t.assertConsistent();
    }

    @Test
    @DisplayName("Only public posts of public accounts can be reposted, because a repost carries a post past its audience")
    void onlyPublicPostsCanBeReposted() {
        // Given
        t.users("ann", "bob", "cal");
        t.follow("bob", "ann", "cal");
        Post followersOnly = t.post(Draft.of("ann", "Just for followers").withAudience(Audience.FOLLOWERS));
        t.p.graph.setPrivate("cal", true);
        Post fromPrivate = t.post("cal", "Public audience, private account");

        // When
        Throwable first = catchThrowable(() -> t.p.posts.repost("bob", followersOnly.id()));
        Throwable second = catchThrowable(() -> t.p.posts.repost("bob", fromPrivate.id()));

        // Then
        assertThat(first).isInstanceOf(SocialException.class)
                .hasMessage("Only public posts from public accounts can be reposted");
        assertThat(second).hasMessage("Only public posts from public accounts can be reposted");
        assertThat(t.p.store.outbox("bob")).isEmpty();
    }

    @Test
    @DisplayName("Who may reply is set by the conversation's root and applies to replies anywhere in it; the root's author may always reply")
    void replyPolicyComesFromTheRoot() {
        // Given
        t.users("ann", "bob", "cal", "dee");
        t.follow("ann", "bob");
        Post root = t.post(Draft.of("ann", "Ask me anything").withReplyPolicy(ReplyPolicy.FOLLOWED));
        Post bobs = t.reply("bob", root, "What is next?");
        Post mentionOnly = t.post(Draft.of("ann", "@dee what do you think?").withReplyPolicy(ReplyPolicy.MENTIONED));

        // When
        Throwable calToRoot = catchThrowable(() -> t.reply("cal", root, "Me too"));
        Throwable calToBob = catchThrowable(() -> t.reply("cal", bobs, "Same question"));
        Post annDeep = t.reply("ann", bobs, "Stay tuned");
        Post deeAnswer = t.reply("dee", mentionOnly, "Looks good");
        Throwable bobAnswer = catchThrowable(() -> t.reply("bob", mentionOnly, "Me?"));

        // Then
        assertThat(calToRoot).isInstanceOf(SocialException.class)
                .hasMessage("@ann limited who can reply to this conversation");
        assertThat(calToBob).hasMessage("@ann limited who can reply to this conversation");
        assertThat(annDeep.parentId()).isEqualTo(bobs.id());
        assertThat(annDeep.rootId()).isEqualTo(root.id());
        assertThat(deeAnswer.rootId()).isEqualTo(mentionOnly.id());
        assertThat(bobAnswer).hasMessage("@ann limited who can reply to this conversation");
        assertThat(root.replyCount()).isEqualTo(1);
        assertThat(bobs.replyCount()).isEqualTo(1);
    }

    @Test
    @DisplayName("Edits are allowed for 30 minutes and five times, keep every version, show everywhere at once and notify only newly mentioned users")
    void editRules() {
        // Given
        t.users("ann", "bob", "cal");
        t.follow("bob", "ann");
        Post post = t.post("ann", "Meet at noon @bob");

        // When
        t.p.posts.edit("ann", post.id(), "Meet at 1pm @bob @cal");
        List<String> bobsFeed = t.latest("bob");
        Throwable unchanged = catchThrowable(() -> t.p.posts.edit("ann", post.id(), "Meet at 1pm @bob @cal"));
        Throwable notTheAuthor = catchThrowable(() -> t.p.posts.edit("bob", post.id(), "Hacked"));
        for (int hour = 2; hour <= 5; hour++) {
            t.p.posts.edit("ann", post.id(), "Meet at " + hour + "pm");
        }
        Throwable sixth = catchThrowable(() -> t.p.posts.edit("ann", post.id(), "Meet at 6pm"));
        Post late = t.post("ann", "Draft one");
        t.tick(Duration.ofMinutes(30));
        Post atTheLimit = t.p.posts.edit("ann", late.id(), "Draft two");
        t.tick(Duration.ofSeconds(1));
        Throwable tooLate = catchThrowable(() -> t.p.posts.edit("ann", late.id(), "Draft three"));

        // Then
        assertThat(bobsFeed).containsExactly("ann: Meet at 1pm @bob @cal");
        assertThat(unchanged).isInstanceOf(SocialException.class).hasMessage("The text is unchanged");
        assertThat(notTheAuthor).hasMessage("Only @ann can edit this post");
        assertThat(sixth).hasMessage("A post can be edited at most 5 times");
        assertThat(post.versions()).extracting(Post.Version::text).containsExactly("Meet at noon @bob",
                "Meet at 1pm @bob @cal", "Meet at 2pm", "Meet at 3pm", "Meet at 4pm", "Meet at 5pm");
        assertThat(t.p.posts.view("bob", post.id()).edited()).isTrue();
        assertThat(t.inbox("bob")).containsExactly("@ann mentioned you: \"Meet at 5pm\"");
        assertThat(t.inbox("cal")).containsExactly("@ann mentioned you: \"Meet at 5pm\"");
        assertThat(atTheLimit.text()).isEqualTo("Draft two");
        assertThat(tooLate).hasMessage("A post can only be edited in the first 30 minutes");
    }

    @Test
    @DisplayName("Only the author can delete, deleting twice is harmless, a deleted post's reposts and reply count go with it, and only those who could have seen it are told it was deleted")
    void deleteRules() {
        // Given
        t.users("ann", "bob", "cal", "dee");
        t.follow("dee", "cal");
        Post post = t.post("ann", "Hot take");
        t.p.posts.repost("cal", post.id());
        Post reply = t.reply("bob", post, "Disagree");
        List<String> deeBefore = t.latest("dee");
        Post forFollowers = t.p.posts.publish(Draft.of("cal", "Just for followers").withAudience(Audience.FOLLOWERS));

        // When
        Throwable notTheAuthor = catchThrowable(() -> t.p.posts.delete("bob", post.id()));
        boolean replyDeleted = t.p.posts.delete("bob", reply.id());
        boolean deleted = t.p.posts.delete("ann", post.id());
        boolean deletedAgain = t.p.posts.delete("ann", post.id());
        t.p.posts.delete("cal", forFollowers.id());

        // Then
        assertThat(deeBefore).containsExactly("ann: Hot take [reposted by cal]");
        assertThat(notTheAuthor).isInstanceOf(SocialException.class).hasMessage("Only @ann can delete this post");
        assertThat(replyDeleted).isTrue();
        assertThat(post.replyCount()).isZero();
        assertThat(deleted).isTrue();
        assertThat(deletedAgain).isFalse();
        assertThat(t.latest("dee")).isEmpty();
        assertThatThrownBy(() -> t.p.posts.view("dee", post.id())).hasMessage("This post was deleted");
        assertThatThrownBy(() -> t.p.posts.view("dee", forFollowers.id())).hasMessage("This post was deleted");
        assertThatThrownBy(() -> t.p.posts.view("ann", forFollowers.id())).hasMessage("This post is unavailable");
        t.assertConsistent();
    }

    @Test
    @DisplayName("A thread keeps a placeholder for a deleted or hidden post that has visible replies, and leaves out hidden posts with none")
    void threadsKeepTheirShape() {
        // Given
        t.users("ann", "bob", "cal", "dee", "eve", "hal", "ivy");
        Post root = t.post("ann", "Which trail?");
        Post bobs = t.reply("bob", root, "North ridge");
        Post cals = t.reply("cal", bobs, "Too steep");
        t.reply("dee", root, "Lake loop");
        t.follow("ivy", "hal");
        Post hals = t.post(Draft.of("hal", "Only my followers know").withAudience(Audience.FOLLOWERS).inReplyTo(root.id()));
        t.reply("ivy", hals, "Ha, the secret one");
        t.p.graph.block("dee", "eve");
        t.p.posts.delete("bob", bobs.id());

        // When
        List<ThreadLine> thread = t.p.posts.thread("eve", cals.id());

        // Then
        assertThat(thread)
                .extracting(line -> "  ".repeat(line.depth())
                        + (line.hidden() ? "[" + line.placeholder() + "]" : line.post().author() + ": " + line.post().text()))
                .containsExactly(
                        "ann: Which trail?",
                        "  [This post was deleted]",
                        "    cal: Too steep",
                        "  [This post is unavailable]",
                        "    ivy: Ha, the secret one");
    }

    @Test
    @DisplayName("A listener that fails does not fail the post or stop the listeners after it, and the event is kept for replay")
    void aFailingListenerIsIsolated() {
        // Given
        t.users("ann", "bob");
        t.follow("bob", "ann");
        List<Long> heardAfterTheFailure = new ArrayList<>();
        t.p.posts.addListener(new PostListener() {
            @Override
            public void published(Post post) {
                throw new IllegalStateException("search index unreachable");
            }
        });
        t.p.posts.addListener(new PostListener() {
            @Override
            public void published(Post post) {
                heardAfterTheFailure.add(post.id());
            }
        });

        // When
        Post post = t.post("ann", "Still delivered");

        // Then
        assertThat(t.latest("bob")).containsExactly("ann: Still delivered");
        assertThat(heardAfterTheFailure).containsExactly(post.id());
        assertThat(t.p.posts.deadLetters())
                .containsExactly("published ORIGINAL " + post.id() + " by @ann: search index unreachable");
        assertThat(t.p.check()).containsExactly("Not delivered to every listener: published ORIGINAL " + post.id()
                + " by @ann: search index unreachable");
    }

    @Test
    @DisplayName("Likes count each user once, and a like can be taken back even after the liker is blocked")
    void likeRules() {
        // Given
        t.users("ann", "bob");
        Post post = t.post("ann", "Sunset");

        // When
        boolean first = t.p.posts.like("bob", post.id());
        boolean second = t.p.posts.like("bob", post.id());
        t.p.graph.block("ann", "bob");
        Throwable likeWhileBlocked = catchThrowable(() -> t.p.posts.like("bob", post.id()));
        boolean unliked = t.p.posts.unlike("bob", post.id());

        // Then
        assertThat(first).isTrue();
        assertThat(second).isFalse();
        assertThat(likeWhileBlocked).isInstanceOf(SocialException.class).hasMessage("This post is unavailable");
        assertThat(unliked).isTrue();
        assertThat(post.likeCount()).isZero();
        t.assertConsistent();
    }

    @Test
    @DisplayName("Retrying a reply returns the first one even if the post replied to was deleted in between")
    void aRetriedReplySurvivesItsParentsDeletion() {
        // Given
        t.users("ann", "bob");
        Post root = t.post("ann", "Anyone up for a walk?");
        Draft reply = Draft.of("bob", "Me!").inReplyTo(root.id()).withKey("tap-1");
        Post first = t.post(reply);

        // When
        t.p.posts.delete("ann", root.id());

        // Then
        assertThat(t.post(reply)).isSameAs(first);
        assertThatThrownBy(() -> t.post(reply.withKey("tap-2"))).hasMessage("This post was deleted");
    }
}
