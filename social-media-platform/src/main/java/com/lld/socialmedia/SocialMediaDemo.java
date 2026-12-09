package com.lld.socialmedia;

import com.lld.socialmedia.feed.FeedItem;
import com.lld.socialmedia.feed.FeedPage;
import com.lld.socialmedia.graph.FollowResult;
import com.lld.socialmedia.id.Snowflake;
import com.lld.socialmedia.notify.Notification;
import com.lld.socialmedia.post.Audience;
import com.lld.socialmedia.post.Draft;
import com.lld.socialmedia.post.Post;
import com.lld.socialmedia.post.PostListener;
import com.lld.socialmedia.post.ReplyPolicy;
import com.lld.socialmedia.post.ThreadLine;
import com.lld.socialmedia.trend.Trend;
import com.lld.socialmedia.trend.TrendSettings;
import com.lld.socialmedia.trend.TrendingService;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.Executor;

/**
 * A scripted tour of the platform: ids, the follow graph, hybrid fan-out, feeds, ranking, privacy, threads, trending,
 * notifications, idempotency and rate limits, failure isolation and the consistency check. Deterministic: the clock
 * only moves when the script moves it.
 */
public final class SocialMediaDemo {

    private static final Instant START = Instant.parse("2026-03-02T09:00:00Z");

    private SocialMediaDemo() {
    }

    public static void main(String[] args) {
        DemoClock clock = new DemoClock(START);
        HoldingExecutor fanout = new HoldingExecutor();
        Settings settings = Settings.defaults()
                .withCelebrityAt(5)
                .withTimelineCapacity(50)
                .withFollowBackfill(3)
                .withFanoutBatch(2)
                .withPostRate(100, Duration.ofSeconds(1));
        SocialPlatform p = new SocialPlatform(clock, settings, TrendSettings.defaults().withMinMentions(5), fanout, 42);
        for (String handle : List.of("ana", "ben", "cara", "dev", "eli", "fern", "gil", "hana", "ivo", "june", "kai",
                "lena", "milo", "nora", "omar", "pia", "town_crier")) {
            p.users.register(handle, capitalised(handle));
        }

        ids(p);
        graph(p);
        fanOut(p, fanout);
        inactive(p, clock);
        latest(p);
        top(p, clock);
        privacy(p);
        threads(p);
        trending(p, clock);
        notifications(p);
        writesThatRetry(clock);
        consistency(p);
    }

    private static void ids(SocialPlatform p) {
        section("1. Snowflake ids: sortable, decodable, made without coordination");
        Post first = p.posts.publish(Draft.of("ivo", "Hello, world"));
        Post second = p.posts.publish(Draft.of("ivo", "Hello again"));
        for (Post post : List.of(first, second)) {
            System.out.printf("post %d -> made at %s by worker %d, sequence %d%n", post.id(),
                    Snowflake.timeOf(post.id()), Snowflake.workerOf(post.id()), Snowflake.sequenceOf(post.id()));
        }
        System.out.println("the second sorts after the first: " + (second.id() > first.id()));
    }

    private static void graph(SocialPlatform p) {
        section("2. The follow graph: requests, blocks, celebrities");
        System.out.println("ben follows ana: " + p.graph.follow("ben", "ana"));
        p.graph.follow("cara", "ana");
        p.graph.follow("dev", "ana");
        p.graph.setPrivate("hana", true);
        FollowResult asked = p.graph.follow("dev", "hana");
        p.graph.approve("hana", "dev");
        System.out.println("dev asks to follow private hana: " + asked + "; hana approves; dev follows hana: "
                + p.graph.follows("dev", "hana"));
        p.graph.follow("omar", "ana");
        p.graph.block("ana", "omar");
        System.out.println("ana blocks omar: omar still follows ana? " + p.graph.follows("omar", "ana")
                + "; omar tries again: " + refusal(() -> p.graph.follow("omar", "ana")));
        for (String reader : List.of("ben", "cara", "dev", "eli", "fern", "gil")) {
            p.graph.follow(reader, "town_crier");
        }
        System.out.println("town_crier has " + p.graph.followerCount("town_crier") + " followers: celebrity "
                + p.graph.isCelebrity("town_crier") + " (from 5, until it drops below "
                + p.settings.ordinaryBelow() + ")");
    }

    private static void fanOut(SocialPlatform p, HoldingExecutor fanout) {
        section("3. Hybrid fan-out: push for most, pull for celebrities");
        fanout.hold();
        p.posts.publish(Draft.of("ana", "Morning all"));
        System.out.println("ana posts; " + fanout.waiting() + " fan-out task waiting");
        System.out.println("  ana already sees the post: " + latest(p, "ana") + "; ben does not yet: " + latest(p, "ben"));
        int ran = fanout.release();
        System.out.println("  fan-out ran " + ran + " tasks (1 plan, then deliveries to 3 followers in batches of 2): ben sees "
                + latest(p, "ben") + "; timeline writes " + p.feed.timelineWrites());
        Post storm = p.posts.publish(Draft.of("town_crier", "Storm warning tonight"));
        System.out.println("town_crier posts (pulled: " + storm.pulled() + "): timeline writes still "
                + p.feed.timelineWrites() + "; ben's read merges it in: " + latest(p, "ben"));
    }

    private static void inactive(SocialPlatform p, DemoClock clock) {
        section("4. Inactive followers: skipped by fan-out, rebuilt by a k-way merge on return");
        p.graph.follow("eli", "cara");
        p.posts.publish(Draft.of("cara", "Packing for the mountains"));
        clock.advance(Duration.ofDays(31));
        p.posts.publish(Draft.of("cara", "Back from the mountains"));
        System.out.println("31 days on, cara posts; eli's timeline stale: " + p.feed.timelineStale("eli")
                + ", entries: " + p.feed.timelineSize("eli"));
        List<String> rebuilt = latest(p, "eli");
        System.out.println("eli returns; rebuilds so far " + p.feed.rebuilds() + "; feed: " + rebuilt);
    }

    private static void latest(SocialPlatform p) {
        section("5. The latest feed: id cursors, the reply rule, one line per reposted post");
        p.graph.follow("june", "fern");
        for (int i = 1; i <= 5; i++) {
            p.posts.publish(Draft.of("fern", "Photo " + i));
        }
        FeedPage first = p.feed.latest("june", null, 2);
        p.posts.publish(Draft.of("fern", "Photo 6"));
        FeedPage second = p.feed.latest("june", first.nextCursor(), 2);
        System.out.println("june's page 1: " + render(first.items()) + " (fern posts Photo 6 now)");
        System.out.println("june's page 2: " + render(second.items()) + "; a fresh page 1: "
                + render(p.feed.latest("june", null, 2).items()));
        p.graph.follow("dev", "ben");
        p.graph.follow("gil", "ben");
        Post question = p.posts.publish(Draft.of("ana", "Best bakery in town?"));
        p.posts.publish(Draft.of("ben", "The one by the station").inReplyTo(question.id()));
        String reply = "ben: The one by the station";
        System.out.println("ben replies to ana: dev (follows both) gets the reply: " + latest(p, "dev").contains(reply)
                + "; gil (follows ben only): " + latest(p, "gil").contains(reply));
        Post scoop = p.posts.publish(Draft.of("ivo", "Bridge reopens Monday"));
        p.graph.follow("june", "dev");
        p.graph.follow("june", "eli");
        p.posts.repost("dev", scoop.id());
        p.posts.repost("eli", scoop.id());
        System.out.println("dev and eli both repost ivo; june sees it once: " + latest(p, "june").get(0));
    }

    private static void top(SocialPlatform p, DemoClock clock) {
        section("6. The top feed: engagement x affinity x freshness, diversity, frozen sessions");
        p.graph.follow("kai", "nora");
        p.graph.follow("kai", "omar");
        p.graph.follow("kai", "pia");
        Post liked = p.posts.publish(Draft.of("nora", "Ferry timetable changes"));
        Post second = p.posts.publish(Draft.of("nora", "Ferry photos"));
        for (String fan : List.of("ana", "ben", "cara")) {
            p.posts.like(fan, liked.id());
        }
        p.posts.like("ana", second.id());
        clock.advance(Duration.ofHours(1));
        Post friend = p.posts.publish(Draft.of("omar", "New mural on Dock Street"));
        p.posts.like("kai", friend.id());
        p.posts.publish(Draft.of("pia", "Quiet morning"));
        System.out.println("kai's latest: " + latest(p, "kai"));
        System.out.println("kai's top:    " + top(p, "kai"));
        FeedPage page = p.feed.top("kai", null, 2);
        for (String fan : List.of("dev", "eli", "fern", "gil", "hana")) {
            p.posts.like(fan, second.id());
        }
        FeedPage next = p.feed.top("kai", page.nextCursor(), 2);
        System.out.println("page 1 " + render(page.items()) + "; Ferry photos gets 5 more likes; page 2 keeps the frozen order "
                + render(next.items()));
        clock.advance(Duration.ofMinutes(10));
        System.out.println("10 minutes later page 2's cursor says: " + refusal(() -> p.feed.top("kai", page.nextCursor(), 2)));
    }

    private static void privacy(SocialPlatform p) {
        section("7. Privacy: audiences, close friends, protected replies, going private");
        p.graph.follow("lena", "ana");
        p.graph.follow("milo", "ana");
        p.graph.addCloseFriend("ana", "lena");
        Post circle = p.posts.publish(Draft.of("ana", "Surprise party on Friday").withAudience(Audience.CLOSE_FRIENDS));
        System.out.println("close-friends post: lena sees it " + canView(p, "lena", circle) + ", milo (a follower) "
                + canView(p, "milo", circle));
        p.graph.removeCloseFriend("ana", "lena");
        System.out.println("ana takes lena off the list: lena now sees it " + canView(p, "lena", circle));
        Post moving = p.posts.publish(Draft.of("ana", "Moving house next week").withAudience(Audience.FOLLOWERS));
        Post offer = p.posts.publish(Draft.of("ben", "Need a hand with boxes?").inReplyTo(moving.id()));
        System.out.println("ben's public reply to ana's followers-only post: gil (follows ben, not ana) sees it "
                + canView(p, "gil", offer) + "; cara (follows ana) " + canView(p, "cara", offer));
        Post letter = p.posts.publish(Draft.of("ivo", "Open letter to the council"));
        p.posts.repost("dev", letter.id());
        String reposted = "ivo: Open letter to the council [reposted by dev]";
        System.out.println("june sees dev's repost of ivo: " + latest(p, "june").contains(reposted));
        p.graph.setPrivate("ivo", true);
        System.out.println("ivo goes private: june (not a follower) still sees it: " + latest(p, "june").contains(reposted)
                + "; reposting it: " + refusal(() -> p.posts.repost("june", letter.id())));
        p.graph.setPrivate("ivo", false);
    }

    private static void threads(SocialPlatform p) {
        section("8. Threads: placeholders keep the shape, the root's reply policy governs");
        Post root = p.posts.publish(Draft.of("fern", "Which trail this weekend?").withReplyPolicy(ReplyPolicy.FOLLOWED));
        p.graph.follow("fern", "ben");
        p.graph.follow("fern", "cara");
        Post north = p.posts.publish(Draft.of("ben", "North ridge").inReplyTo(root.id()));
        p.posts.publish(Draft.of("cara", "Too steep for me").inReplyTo(north.id()));
        p.posts.publish(Draft.of("fern", "Lake loop then").inReplyTo(root.id()));
        System.out.println("gil (not followed by fern) tries to reply: "
                + refusal(() -> p.posts.publish(Draft.of("gil", "Me too!").inReplyTo(north.id()))));
        p.posts.delete("ben", north.id());
        for (ThreadLine line : p.posts.thread("june", root.id())) {
            System.out.println("  " + "  ".repeat(line.depth()) + (line.hidden() ? "[" + line.placeholder() + "]"
                    : line.post().author() + ": " + line.post().text()));
        }
    }

    private static void trending(SocialPlatform p, DemoClock clock) {
        section("9. Trending: velocity over volume, one vote per user, public posts only");
        Instant now = clock.instant();
        for (int i = 0; i < 72; i++) {
            p.trends.record("regular" + i, List.of("coffee"), now.minus(Duration.ofMinutes(415 - 5L * i)));
        }
        System.out.println("history: 72 users used #coffee over the previous six hours (12 an hour)");
        String[] coffee = {"ana", "ben", "cara", "dev", "eli", "fern", "gil", "ivo", "june", "kai", "lena", "milo"};
        for (String user : coffee) {
            p.posts.publish(Draft.of(user, "First #coffee of the day"));
        }
        String[] eclipse = {"ana", "ben", "cara", "dev", "eli", "fern", "gil"};
        for (String user : eclipse) {
            p.posts.publish(Draft.of(user, "Look up! #eclipse"));
        }
        p.posts.publish(Draft.of("ana", "Still watching the #eclipse"));
        p.posts.publish(Draft.of("milo", "Shh #eclipse").withAudience(Audience.FOLLOWERS));
        System.out.println("this hour: 12 users post #coffee; 7 post #eclipse, ana twice, plus milo to followers only");
        System.out.println("mentions: #coffee " + p.trends.mentions("coffee") + ", #eclipse " + p.trends.mentions("eclipse"));
        for (Trend trend : p.trends.trending(5)) {
            System.out.printf(Locale.ROOT, "trending #%s: %d users, %.1f expected, velocity %.2f%n", trend.hashtag(),
                    trend.mentions(), trend.expected(), trend.velocity());
        }
        System.out.println("#coffee is bigger but normal for the hour (12 expected, velocity 1.00 < "
                + TrendingService.MIN_VELOCITY + "), so it does not trend");
    }

    private static void notifications(SocialPlatform p) {
        section("10. Notifications: grouped, deduplicated, retracted, filtered");
        Post sunrise = p.posts.publish(Draft.of("june", "Sunrise over the bay"));
        p.notifications.markAllRead("june");
        for (String fan : List.of("dev", "eli", "fern", "gil")) {
            p.posts.like(fan, sunrise.id());
        }
        System.out.println("june: " + inbox(p, "june"));
        p.posts.unlike("gil", sunrise.id());
        System.out.println("gil unlikes before june reads: " + inbox(p, "june"));
        p.graph.mute("june", "ivo");
        p.posts.like("ivo", sunrise.id());
        p.posts.publish(Draft.of("ivo", "@june great shot"));
        System.out.println("june muted ivo, who then likes the post and mentions june: " + inbox(p, "june") + ", unread "
                + p.notifications.unreadCount("june"));
    }

    private static void writesThatRetry(DemoClock clock) {
        section("11. Retries, rate limits and failing listeners");
        SocialPlatform small = new SocialPlatform(clock, Settings.defaults().withPostRate(3, Duration.ofSeconds(10)),
                TrendSettings.defaults(), Runnable::run, 43);
        small.users.register("ana", "Ana");
        Draft draft = Draft.of("ana", "Launch day!").withKey("req-7");
        Post first = small.posts.publish(draft);
        Post retry = small.posts.publish(draft);
        System.out.println("same key twice -> same post: " + (first.id() == retry.id()) + "; same key, other text: "
                + refusal(() -> small.posts.publish(Draft.of("ana", "Launch week!").withKey("req-7"))));
        small.posts.publish(Draft.of("ana", "Two"));
        small.posts.publish(Draft.of("ana", "Three"));
        System.out.println("a 4th post within the burst of 3: " + refusal(() -> small.posts.publish(Draft.of("ana", "Four"))));
        clock.advance(Duration.ofSeconds(10));
        System.out.println("10 s later: " + small.posts.publish(Draft.of("ana", "Four")).text() + " is allowed");
        small.posts.addListener(new PostListener() {
            @Override
            public void published(Post post) {
                throw new IllegalStateException("search index unreachable");
            }
        });
        clock.advance(Duration.ofSeconds(10));
        small.posts.publish(Draft.of("ana", "Indexed later"));
        System.out.println("a failing listener does not fail the post; kept for replay: "
                + small.posts.deadLetters().get(0).replaceAll("\\d{6,}", "<id>"));
    }

    private static void consistency(SocialPlatform p) {
        section("12. Consistency check");
        List<String> problems = p.check();
        System.out.println(problems.isEmpty() ? "all invariants hold" : String.join("\n", problems));
    }

    // ---- helpers ---------------------------------------------------------------------------------------------------

    private static List<String> latest(SocialPlatform p, String reader) {
        return render(p.feed.latest(reader, null, 20).items());
    }

    private static List<String> top(SocialPlatform p, String reader) {
        return render(p.feed.top(reader, null, 20).items());
    }

    private static List<String> render(List<FeedItem> items) {
        return items.stream().map(item -> {
            String line = item.post().author() + ": " + item.post().text();
            return item.repostedBy() == null ? line : line + " [reposted by " + item.repostedBy() + "]";
        }).toList();
    }

    private static List<String> inbox(SocialPlatform p, String user) {
        return p.notifications.inbox(user, 10).stream().map(Notification::text).toList();
    }

    private static boolean canView(SocialPlatform p, String viewer, Post post) {
        try {
            p.posts.view(viewer, post.id());
            return true;
        } catch (SocialException hidden) {
            return false;
        }
    }

    private static String refusal(Runnable action) {
        try {
            action.run();
            return "allowed";
        } catch (SocialException refused) {
            return "\"" + refused.getMessage() + "\"";
        }
    }

    private static String capitalised(String handle) {
        return Character.toUpperCase(handle.charAt(0)) + handle.substring(1).replace('_', ' ');
    }

    private static void section(String title) {
        System.out.println();
        System.out.println("== " + title + " ==");
    }

    /** A clock that moves only when the script moves it. */
    private static final class DemoClock extends Clock {
        private Instant now;

        DemoClock(Instant start) {
            this.now = start;
        }

        void advance(Duration duration) {
            now = now.plus(duration);
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }

    /** Runs fan-out tasks at once, unless told to hold them, as a queue in front of workers would. */
    private static final class HoldingExecutor implements Executor {
        private final Deque<Runnable> waiting = new ArrayDeque<>();
        private boolean holding;

        @Override
        public void execute(Runnable task) {
            if (holding) {
                waiting.addLast(task);
            } else {
                task.run();
            }
        }

        void hold() {
            holding = true;
        }

        int waiting() {
            return waiting.size();
        }

        /** Stops holding and runs everything that waited, including tasks they queue. Returns how many ran. */
        int release() {
            int ran = 0;
            while (!waiting.isEmpty()) {
                waiting.pollFirst().run();
                ran++;
            }
            holding = false;
            return ran;
        }
    }
}
