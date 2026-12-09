package com.lld.socialmedia;

import com.lld.socialmedia.feed.FeedItem;
import com.lld.socialmedia.graph.SocialGraph;
import com.lld.socialmedia.post.Draft;
import com.lld.socialmedia.post.Post;
import com.lld.socialmedia.support.MutableClock;
import com.lld.socialmedia.support.TestPlatform;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

class ConcurrencyTest {

    @Test
    @DisplayName("Follows, unfollows, requests, approvals, blocks and privacy switches from eight threads leave a graph whose every invariant holds")
    void theGraphStaysConsistentUnderContention() throws Exception {
        // Given
        TestPlatform t = new TestPlatform();
        List<String> users = handles("user", 12);
        users.forEach(t::users);
        SocialGraph graph = t.p.graph;
        graph.setPrivate("user00", true);
        graph.setPrivate("user01", true);

        // When
        runTogether(8, worker -> {
            Random random = new Random(worker);
            for (int i = 0; i < 3_000; i++) {
                String a = users.get(random.nextInt(users.size()));
                String b = users.get(random.nextInt(users.size()));
                if (a.equals(b)) {
                    continue;
                }
                try {
                    switch (random.nextInt(10)) {
                        case 0, 1, 2 -> graph.follow(a, b);
                        case 3 -> graph.unfollow(a, b);
                        case 4 -> graph.block(a, b);
                        case 5, 6 -> graph.unblock(a, b);
                        case 7 -> {
                            List<String> pending = graph.pendingRequests(a);
                            if (!pending.isEmpty()) {
                                graph.approve(a, pending.get(random.nextInt(pending.size())));
                            }
                        }
                        case 8 -> graph.addCloseFriend(a, b);
                        default -> graph.setPrivate(a, random.nextBoolean());
                    }
                } catch (SocialException refused) {
                    // blocked, not a follower, request withdrawn: refusals are part of the mix
                }
            }
        });

        // Then
        assertThat(users.stream().mapToInt(graph::followerCount).sum()).isPositive();
        t.assertConsistent();
    }

    @Test
    @DisplayName("Sixteen threads liking, reposting and retrying the same keyed post are each counted exactly once")
    void concurrentWritesAreCountedOnce() throws Exception {
        // Given
        TestPlatform t = new TestPlatform();
        t.users("ann");
        List<String> fans = handles("fan", 16);
        fans.forEach(t::users);
        Post post = t.post("ann", "Popular post");
        Set<Long> keyedIds = ConcurrentHashMap.newKeySet();

        // When
        runTogether(16, worker -> {
            String fan = fans.get(worker);
            for (int i = 0; i < 3; i++) {
                t.p.posts.like(fan, post.id());
                t.p.posts.repost(fan, post.id());
                keyedIds.add(t.post(Draft.of("ann", "Once only").withKey("retry-me")).id());
            }
        });

        // Then
        assertThat(post.likeCount()).isEqualTo(16);
        assertThat(post.repostCount()).isEqualTo(16);
        assertThat(keyedIds).hasSize(1);
        assertThat(t.p.store.outbox("ann")).hasSize(2);
        assertThat(t.p.notifications.unreadCount("ann")).isEqualTo(2);
        assertThat(t.p.notifications.inbox("ann", 10)).allSatisfy(n -> assertThat(n.actors()).hasSize(16));
        t.assertConsistent();
    }

    @Test
    @DisplayName("Posting, following, blocking and reading in parallel with a background fan-out pool never shows a reader what they may not see, and every invariant holds afterwards")
    void theWholePlatformStaysConsistentUnderLoad() throws Exception {
        // Given
        ExecutorService fanout = Executors.newFixedThreadPool(4);
        Settings settings = TestPlatform.settings().withCelebrityAt(6).withTimelineCapacity(30)
                .withPostRate(1_000_000, Duration.ofMillis(1));
        SocialPlatform p = new SocialPlatform(new MutableClock(TestPlatform.START), settings,
                TestPlatform.trendSettings(), fanout, 3);
        List<String> users = handles("u", 20);
        users.forEach(handle -> p.users.register(handle, handle));
        List<Long> posts = new CopyOnWriteArrayList<>();
        posts.add(p.posts.publish(Draft.of("u00", "First #hello")).id());

        // When
        runTogether(6, worker -> {
            Random random = new Random(100 + worker);
            for (int i = 0; i < 1_500; i++) {
                String a = users.get(random.nextInt(users.size()));
                String b = users.get(random.nextInt(users.size()));
                long target = posts.get(random.nextInt(posts.size()));
                try {
                    switch (random.nextInt(12)) {
                        case 0, 1 -> posts.add(p.posts.publish(Draft.of(a, "Post " + i + " #topic" + (i % 3))).id());
                        case 2 -> posts.add(p.posts.publish(Draft.of(a, "Reply " + i).inReplyTo(target)).id());
                        case 3, 4 -> p.graph.follow(a, b);
                        case 5 -> p.graph.unfollow(a, b);
                        case 6 -> p.posts.like(a, target);
                        case 7 -> p.posts.repost(a, target);
                        case 8 -> p.graph.block(a, b);
                        case 9 -> p.graph.unblock(a, b);
                        case 10 -> p.feed.latest(a, null, 20);
                        default -> p.feed.top(a, null, 20);
                    }
                } catch (SocialException refused) {
                    // hidden posts, blocked follows and self-follows are refused along the way
                }
            }
        });
        fanout.shutdown();
        boolean drained = fanout.awaitTermination(30, TimeUnit.SECONDS);

        // Then
        assertThat(drained).isTrue();
        assertThat(posts).hasSizeGreaterThan(500);
        assertThat(p.check()).isEmpty();
        for (String reader : users) {
            List<FeedItem> seen = new ArrayList<>(p.feed.latest(reader, null, 100).items());
            seen.addAll(p.feed.top(reader, null, 100).items());
            assertThat(seen).allSatisfy(item -> {
                Post shown = p.store.require(item.post().id());
                String source = item.repostedBy() != null ? item.repostedBy() : shown.author();
                assertThat(p.visibility.canSee(reader, shown)).isTrue();
                assertThat(source.equals(reader) || p.graph.follows(reader, source)).isTrue();
                assertThat(source.equals(reader) || !p.graph.muted(reader, source)).isTrue();
            });
        }
    }

    private static List<String> handles(String prefix, int count) {
        List<String> handles = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            handles.add(prefix + String.format("%02d", i));
        }
        return handles;
    }

    private interface Worker {
        void run(int worker) throws Exception;
    }

    /** Starts {@code threads} workers at the same moment and waits for all of them, rethrowing any failure. */
    private static void runTogether(int threads, Worker body) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<Void>> futures = new ArrayList<>();
        for (int w = 0; w < threads; w++) {
            int worker = w;
            Callable<Void> task = () -> {
                start.await();
                body.run(worker);
                return null;
            };
            futures.add(pool.submit(task));
        }
        start.countDown();
        try {
            for (Future<Void> future : futures) {
                future.get(60, TimeUnit.SECONDS);
            }
        } finally {
            pool.shutdownNow();
        }
    }
}
