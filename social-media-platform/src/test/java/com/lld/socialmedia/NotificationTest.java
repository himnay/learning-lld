package com.lld.socialmedia;

import com.lld.socialmedia.notify.Notification;
import com.lld.socialmedia.post.Audience;
import com.lld.socialmedia.post.Draft;
import com.lld.socialmedia.post.Post;
import com.lld.socialmedia.support.TestPlatform;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.groups.Tuple.tuple;

class NotificationTest {

    private final TestPlatform t = new TestPlatform();

    @Test
    @DisplayName("Unread likes on one post merge into one line that names the two newest likers and counts the rest")
    void likesAreGrouped() {
        // Given
        t.users("ann", "bob", "cal", "dee", "eve");
        Post post = t.post("ann", "Sunrise over the bay");

        // When
        t.p.posts.like("bob", post.id());
        List<String> afterOne = t.inbox("ann");
        t.p.posts.like("cal", post.id());
        List<String> afterTwo = t.inbox("ann");
        t.p.posts.like("dee", post.id());
        List<String> afterThree = t.inbox("ann");
        t.p.posts.like("eve", post.id());

        // Then
        assertThat(afterOne).containsExactly("@bob liked your post \"Sunrise over the bay\"");
        assertThat(afterTwo).containsExactly("@cal and @bob liked your post \"Sunrise over the bay\"");
        assertThat(afterThree).containsExactly("@dee, @cal and @bob liked your post \"Sunrise over the bay\"");
        assertThat(t.inbox("ann")).containsExactly("@eve, @dee and 2 others liked your post \"Sunrise over the bay\"");
        assertThat(t.p.notifications.inbox("ann", 10).get(0).actors()).containsExactly("eve", "dee", "cal", "bob");
        assertThat(t.p.notifications.unreadCount("ann")).isEqualTo(1);
    }

    @Test
    @DisplayName("No one is notified about their own actions or by accounts they mute")
    void selfActionsAndMutedAccountsAreSilent() {
        // Given
        t.users("ann", "bob", "cal");
        Post post = t.post("ann", "Quiet day");
        t.p.graph.mute("ann", "cal");

        // When
        t.p.posts.like("ann", post.id());
        t.reply("ann", post, "Talking to myself");
        t.p.posts.like("cal", post.id());
        t.post("cal", "Hey @ann");
        t.follow("cal", "ann");
        List<String> beforeBob = t.inbox("ann");
        t.p.posts.like("bob", post.id());

        // Then
        assertThat(beforeBob).isEmpty();
        assertThat(t.inbox("ann")).containsExactly("@bob liked your post \"Quiet day\"");
        assertThat(t.p.notifications.unreadCount("ann")).isEqualTo(1);
    }

    @Test
    @DisplayName("Like, unlike, like again notifies once; an unlike before reading takes the notification back, an unlike after reading does not")
    void likeFlappingNotifiesOnce() {
        // Given
        t.users("ann", "bob");
        Post post = t.post("ann", "Hot soup");

        // When
        t.p.posts.like("bob", post.id());
        int afterLike = t.p.notifications.unreadCount("ann");
        t.p.posts.unlike("bob", post.id());
        int afterUnlike = t.p.notifications.unreadCount("ann");
        t.p.posts.like("bob", post.id());
        int afterLikingAgain = t.p.notifications.unreadCount("ann");
        t.p.notifications.markAllRead("ann");
        t.p.posts.unlike("bob", post.id());
        t.p.posts.like("bob", post.id());

        // Then
        assertThat(afterLike).isEqualTo(1);
        assertThat(afterUnlike).isZero();
        assertThat(afterLikingAgain).isEqualTo(1);
        assertThat(t.p.notifications.unreadCount("ann")).isZero();
        assertThat(t.p.notifications.inbox("ann", 10))
                .extracting(Notification::text, Notification::read)
                .containsExactly(tuple("@bob liked your post \"Hot soup\"", true));
        t.assertConsistent();
    }

    @Test
    @DisplayName("Reading closes a group: likes that come after it start a new line, and the read line stays as it was")
    void readingStartsANewGroup() {
        // Given
        t.users("ann", "bob", "cal", "dee");
        Post post = t.post("ann", "New bike");
        t.p.posts.like("bob", post.id());
        t.p.notifications.markAllRead("ann");

        // When
        t.p.posts.like("cal", post.id());
        t.p.posts.like("dee", post.id());

        // Then
        assertThat(t.p.notifications.inbox("ann", 10))
                .extracting(Notification::text, Notification::read)
                .containsExactly(
                        tuple("@dee and @cal liked your post \"New bike\"", false),
                        tuple("@bob liked your post \"New bike\"", true));
        assertThat(t.p.notifications.unreadCount("ann")).isEqualTo(1);
        t.assertConsistent();
    }

    @Test
    @DisplayName("Mentions notify only users who may see the post, and a reply does not notify its parent's author a second time as a mention")
    void mentionsRespectVisibility() {
        // Given
        t.users("ann", "bob", "cal", "dee");
        t.follow("bob", "ann");

        // When
        t.post(Draft.of("ann", "Lunch with @bob and @cal?").withAudience(Audience.FOLLOWERS));
        Post open = t.post("ann", "Open question");
        t.reply("dee", open, "@ann I agree");

        // Then
        assertThat(t.inbox("bob")).containsExactly("@ann mentioned you: \"Lunch with @bob and @cal?\"");
        assertThat(t.inbox("cal")).isEmpty();
        assertThat(t.inbox("ann")).containsExactly("@dee replied: \"@ann I agree\"", "@bob followed you");
    }

    @Test
    @DisplayName("A deleted post's notifications disappear, and so do notifications from someone blocked later")
    void laterDeletesAndBlocksApplyToOldNotifications() {
        // Given
        t.users("ann", "bob", "cal");
        Post first = t.post("ann", "First");
        Post second = t.post("ann", "Second");
        t.p.posts.like("bob", first.id());
        t.p.posts.like("cal", second.id());

        // When
        t.p.posts.delete("ann", first.id());
        List<String> afterDelete = t.inbox("ann");
        t.p.graph.block("ann", "cal");

        // Then
        assertThat(afterDelete).containsExactly("@cal liked your post \"Second\"");
        assertThat(t.inbox("ann")).isEmpty();
        assertThat(t.p.notifications.unreadCount("ann")).isZero();
    }

    @Test
    @DisplayName("A follow request notifies once however often it is re-sent, approval tells the requester, and an unread follow is taken back on unfollow")
    void followNotifications() {
        // Given
        t.users("ann", "bob", "cal", "dee");
        t.p.graph.setPrivate("ann", true);

        // When
        t.follow("bob", "ann");
        t.p.graph.cancelRequest("bob", "ann");
        t.follow("bob", "ann");
        t.p.graph.approve("ann", "bob");
        t.follow("cal", "dee");
        List<String> deeBeforeUnfollow = t.inbox("dee");
        t.p.graph.unfollow("cal", "dee");

        // Then
        assertThat(t.inbox("ann")).containsExactly("@bob asked to follow you");
        assertThat(t.inbox("bob")).containsExactly("@ann accepted your follow request");
        assertThat(deeBeforeUnfollow).containsExactly("@cal followed you");
        assertThat(t.inbox("dee")).isEmpty();
        t.assertConsistent();
    }

    @Test
    @DisplayName("An inbox keeps only its 200 newest notifications")
    void inboxesAreBounded() {
        // Given
        t.users("ann", "bob");
        Post newest = null;
        for (int i = 1; i <= 201; i++) {
            newest = t.post("ann", "Post " + i);
        }
        Post last = newest;

        // When
        for (Post post : t.p.store.outbox("ann").values()) {
            t.p.posts.like("bob", post.id());
        }

        // Then
        List<Notification> inbox = t.p.notifications.inbox("ann", 500);
        assertThat(inbox).hasSize(200);
        assertThat(inbox.get(0).text()).isEqualTo("@bob liked your post \"Post 1\"");
        assertThat(inbox).noneMatch(n -> n.text().equals("@bob liked your post \"Post 201\""));
        assertThat(last.likeCount()).isEqualTo(1);
        t.assertConsistent();
    }
}
