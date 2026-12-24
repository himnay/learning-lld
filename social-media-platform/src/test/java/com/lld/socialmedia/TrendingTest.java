package com.lld.socialmedia;

import com.lld.socialmedia.post.Audience;
import com.lld.socialmedia.post.Draft;
import com.lld.socialmedia.post.Post;
import com.lld.socialmedia.support.MutableClock;
import com.lld.socialmedia.support.TestPlatform;
import com.lld.socialmedia.trend.BloomFilter;
import com.lld.socialmedia.trend.CountMinSketch;
import com.lld.socialmedia.trend.Trend;
import com.lld.socialmedia.trend.TrendingService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

class TrendingTest {

    private static final Instant START = TestPlatform.START;

    private final MutableClock clock = new MutableClock(START);
    private final TrendingService trends = new TrendingService(clock, TestPlatform.trendSettings());

    @Test
    @DisplayName("A tag rising from nothing outranks a bigger tag that is always this big, which does not trend at all")
    void velocityBeatsVolume() {
        // Given
        for (int i = 0; i < 60; i++) {
            trends.record("base" + i, List.of("coffee"), START.minus(Duration.ofHours(2)).plus(Duration.ofMinutes(i)));
        }
        for (int i = 0; i < 18; i++) {
            trends.record("runner" + i, List.of("marathon"), START.minus(Duration.ofHours(3)));
        }

        // When
        for (int i = 0; i < 10; i++) {
            trends.record("now" + i, List.of("coffee"), START.minus(Duration.ofMinutes(30)));
        }
        for (int i = 0; i < 12; i++) {
            trends.record("racer" + i, List.of("marathon"), START.minus(Duration.ofMinutes(10)));
        }
        for (int i = 0; i < 8; i++) {
            trends.record("sky" + i, List.of("eclipse"), START.minus(Duration.ofMinutes(5)));
        }
        List<Trend> top = trends.trending(10);

        // Then
        assertThat(top).extracting(Trend::hashtag).containsExactly("eclipse", "marathon");
        assertThat(top.get(0).velocity()).isCloseTo(13.0 / 5, within(1e-9));
        assertThat(top.get(1).mentions()).isEqualTo(12);
        assertThat(top.get(1).expected()).isCloseTo(3.0, within(1e-9));
        assertThat(top.get(1).velocity()).isCloseTo(17.0 / 8, within(1e-9));
        assertThat(trends.mentions("coffee")).isEqualTo(10);
    }

    @Test
    @DisplayName("One user counts once per tag per window, however often they use it, and counts again once the window has moved on")
    void eachUserCountsOncePerWindow() {
        // When
        int first = trends.record("ann", List.of("coffee"), START);
        int repeat = trends.record("ann", List.of("coffee", "coffee"), START.plusSeconds(30));
        clock.advance(Duration.ofMinutes(20));
        int laterInTheWindow = trends.record("ann", List.of("coffee"), clock.instant());
        long withinTheWindow = trends.mentions("coffee");
        clock.advance(Duration.ofMinutes(45));
        int nextWindow = trends.record("ann", List.of("coffee"), clock.instant());

        // Then
        assertThat(first).isEqualTo(1);
        assertThat(repeat).isZero();
        assertThat(laterInTheWindow).isZero();
        assertThat(withinTheWindow).isEqualTo(1);
        assertThat(nextWindow).isEqualTo(1);
        assertThat(trends.mentions("coffee")).isEqualTo(1);
    }

    @Test
    @DisplayName("Mentions leave the window as it slides, and a bucket's slot is reset when the ring comes back round to it")
    void theWindowSlidesAndTheRingWraps() {
        // Given
        trends.record("ann", List.of("tea"), START);

        // When
        long now = trends.mentions("tea");
        clock.advance(Duration.ofMinutes(60));
        long anHourLater = trends.mentions("tea");
        clock.advance(Duration.ofHours(6));
        trends.record("bob", List.of("tea"), clock.instant());
        long afterTheRingWrapped = trends.mentions("tea");

        // Then
        assertThat(now).isEqualTo(1);
        assertThat(anHourLater).isZero();
        assertThat(afterTheRingWrapped).isEqualTo(1);
    }

    @Test
    @DisplayName("Events older than the ring are dropped and counted, the oldest bucket still accepts, and events from the future land in the current bucket")
    void lateAndFutureEvents() {
        // When
        int tooLate = trends.record("ann", List.of("tea"), START.minus(Duration.ofMinutes(420)));
        int oldestKept = trends.record("bob", List.of("tea"), START.minus(Duration.ofMinutes(415)));
        int fromTheFuture = trends.record("cal", List.of("tea"), START.plus(Duration.ofHours(2)));

        // Then
        assertThat(tooLate).isZero();
        assertThat(trends.dropped()).isEqualTo(1);
        assertThat(oldestKept).isEqualTo(1);
        assertThat(fromTheFuture).isEqualTo(1);
        assertThat(trends.mentions("tea")).isEqualTo(1);
    }

    @Test
    @DisplayName("A tag needs three different users in the window before it can trend")
    void aTagNeedsEnoughUsers() {
        // Given
        trends.record("ann", List.of("eclipse"), START);
        trends.record("bob", List.of("eclipse"), START);

        // When
        List<Trend> withTwo = trends.trending(5);
        trends.record("cal", List.of("eclipse"), START);
        List<Trend> withThree = trends.trending(5);

        // Then
        assertThat(withTwo).isEmpty();
        assertThat(withThree).extracting(Trend::hashtag).containsExactly("eclipse");
        assertThat(withThree.get(0).velocity()).isCloseTo(8.0 / 5, within(1e-9));
    }

    @Test
    @DisplayName("Public reposts count as votes for the original's tags, while edits, followers-only posts, private accounts and replies in private conversations do not")
    void onlyPublicActivityCounts() {
        // Given
        TestPlatform t = new TestPlatform();
        t.users("ann", "bob", "cal", "dee", "eve", "fay", "gus");
        Post original = t.post("ann", "Total #eclipse today");
        Post quiet = t.post("dee", "Nice weather");
        t.p.graph.setPrivate("fay", true);
        Post secret = t.post(Draft.of("gus", "Secret plans").withAudience(Audience.FOLLOWERS));

        // When
        t.p.posts.repost("bob", original.id());
        t.p.posts.repost("cal", original.id());
        t.p.posts.repost("fay", original.id());
        t.p.posts.edit("dee", quiet.id(), "Nice weather #eclipse");
        t.post(Draft.of("eve", "Watching the #eclipse").withAudience(Audience.FOLLOWERS));
        t.post("fay", "Private #eclipse photos");
        t.reply("gus", secret, "#eclipse party at mine");

        // Then
        assertThat(t.p.trends.mentions("eclipse")).isEqualTo(3);
        assertThat(t.p.trends.trending(5)).extracting(Trend::hashtag).containsExactly("eclipse");
    }

    @Test
    @DisplayName("The Count-Min sketch never underestimates, even when a tiny table forces collisions, and is exact when roomy")
    void countMinNeverUnderestimates() {
        // Given
        CountMinSketch tiny = new CountMinSketch(4, 2);
        CountMinSketch roomy = CountMinSketch.forError(0.001, 0.01);
        Map<String, Integer> truth = new LinkedHashMap<>();
        Random random = new Random(42);

        // When
        for (int i = 0; i < 2_000; i++) {
            String tag = "tag" + random.nextInt(50);
            tiny.add(tag);
            roomy.add(tag);
            truth.merge(tag, 1, Integer::sum);
        }

        // Then
        assertThat(roomy.width()).isEqualTo(2_719);
        assertThat(roomy.depth()).isEqualTo(5);
        assertThat(tiny.total()).isEqualTo(2_000);
        assertThat(truth).allSatisfy((tag, count) -> {
            assertThat(tiny.estimate(tag)).isGreaterThanOrEqualTo(count);
            assertThat(roomy.estimate(tag)).isEqualTo((long) count);
        });
        assertThat(truth).anySatisfy((tag, count) -> assertThat(tiny.estimate(tag)).isGreaterThan(count));
    }

    @Test
    @DisplayName("The Bloom filter has no false negatives and a false-positive rate near its 1% design target")
    void bloomFilterHasNoFalseNegatives() {
        // Given
        BloomFilter filter = BloomFilter.forCapacity(1_000, 0.01);

        // When
        for (int i = 0; i < 1_000; i++) {
            filter.add("member-" + i);
        }
        long falsePositives = IntStream.range(0, 10_000).filter(i -> filter.mightContain("stranger-" + i)).count();

        // Then
        assertThat(IntStream.range(0, 1_000)).allMatch(i -> filter.mightContain("member-" + i));
        assertThat(filter.bits()).isEqualTo(9_586);
        assertThat(filter.hashes()).isEqualTo(7);
        assertThat(falsePositives / 10_000.0).isLessThan(0.02);
        assertThat(filter.expectedFalsePositiveRate()).isCloseTo(0.01, within(0.002));
    }
}
