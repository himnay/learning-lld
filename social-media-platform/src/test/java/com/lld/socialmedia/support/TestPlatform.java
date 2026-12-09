package com.lld.socialmedia.support;

import com.lld.socialmedia.Settings;
import com.lld.socialmedia.SocialPlatform;
import com.lld.socialmedia.feed.FeedItem;
import com.lld.socialmedia.notify.Notification;
import com.lld.socialmedia.post.Draft;
import com.lld.socialmedia.post.Post;
import com.lld.socialmedia.trend.TrendSettings;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.Executor;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * A platform with settings shrunk to test size: celebrities at 4 followers (ordinary again below 2), timelines of 10,
 * a backfill of 3, fan-out batches of 2, trends at 3 users. Fan-out runs inline unless the platform is
 * {@link #deferred()}, in which case it waits in {@link #queue} until the test runs it.
 */
public final class TestPlatform {

    public static final Instant START = Instant.parse("2026-03-02T09:00:00Z");

    public final MutableClock clock = new MutableClock(START);
    public final ManualExecutor queue;
    public final SocialPlatform p;

    public TestPlatform() {
        this(settings(), false);
    }

    public TestPlatform(Settings settings) {
        this(settings, false);
    }

    private TestPlatform(Settings settings, boolean deferred) {
        this.queue = deferred ? new ManualExecutor() : null;
        Executor fanout = deferred ? queue : Runnable::run;
        this.p = new SocialPlatform(clock, settings, trendSettings(), fanout, 7);
    }

    public static TestPlatform deferred() {
        return new TestPlatform(settings(), true);
    }

    public static Settings settings() {
        return Settings.defaults()
                .withCelebrityAt(4)
                .withTimelineCapacity(10)
                .withFollowBackfill(3)
                .withFanoutBatch(2)
                .withSessionSize(50)
                .withPostRate(1_000, Duration.ofSeconds(1));
    }

    public static TrendSettings trendSettings() {
        return new TrendSettings(Duration.ofMinutes(5), 12, 72, 3, 1024, 4, 20, 1_000, 0.01);
    }

    public void users(String... handles) {
        for (String handle : handles) {
            p.users.register(handle, Character.toUpperCase(handle.charAt(0)) + handle.substring(1));
        }
    }

    public void follow(String follower, String... followees) {
        for (String followee : followees) {
            p.graph.follow(follower, followee);
        }
    }

    public Post post(String author, String text) {
        return p.posts.publish(Draft.of(author, text));
    }

    public Post post(Draft draft) {
        return p.posts.publish(draft);
    }

    public Post reply(String author, Post parent, String text) {
        return p.posts.publish(Draft.of(author, text).inReplyTo(parent.id()));
    }

    public void tick(Duration duration) {
        clock.advance(duration);
    }

    /** The reader's first "latest" page, rendered. */
    public List<String> latest(String reader) {
        return render(p.feed.latest(reader, null, 50).items());
    }

    /** The reader's first "top" page, rendered. */
    public List<String> top(String reader) {
        return render(p.feed.top(reader, null, 50).items());
    }

    public List<String> inbox(String user) {
        return p.notifications.inbox(user, 50).stream().map(Notification::text).toList();
    }

    public void assertConsistent() {
        assertThat(p.check()).isEmpty();
    }

    public static List<String> render(List<FeedItem> items) {
        return items.stream().map(TestPlatform::render).toList();
    }

    /** "ann: text", or "ann: text [reposted by bob]". */
    public static String render(FeedItem item) {
        String line = item.post().author() + ": " + item.post().text();
        return item.repostedBy() == null ? line : line + " [reposted by " + item.repostedBy() + "]";
    }
}
