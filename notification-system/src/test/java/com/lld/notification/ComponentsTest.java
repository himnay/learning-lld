package com.lld.notification;

import com.lld.notification.model.Category;
import com.lld.notification.model.Channel;
import com.lld.notification.model.Delivery;
import com.lld.notification.model.Message;
import com.lld.notification.model.Priority;
import com.lld.notification.queue.DeliveryQueue;
import com.lld.notification.resilience.CircuitBreaker;
import com.lld.notification.resilience.ExponentialBackoff;
import com.lld.notification.resilience.TokenBucket;
import com.lld.notification.support.MutableClock;
import com.lld.notification.template.Template;
import com.lld.notification.template.TemplateEngine;
import com.lld.notification.user.QuietHours;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.EnumMap;
import java.util.Locale;
import java.util.Map;
import java.util.SplittableRandom;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ComponentsTest {

    private static final Instant T0 = Instant.parse("2026-06-01T12:00:00Z");

    private static Delivery delivery(long seq, Priority priority, Instant readyAt) {
        return Delivery.queued("D" + seq, seq, "N1", "u1", Channel.EMAIL, Category.TRANSACTIONAL, priority,
                "a@example.com", new Message("s", "b"), readyAt);
    }

    @Test
    @DisplayName("Token bucket refills continuously and never above capacity")
    void tokenBucketRefillsContinuouslyAndNeverAboveCapacity() {
        // Given
        TokenBucket bucket = new TokenBucket(2, Duration.ofHours(1), T0);

        // When / Then
        assertThat(bucket.tryAcquire(T0)).isZero();
        assertThat(bucket.tryAcquire(T0)).isZero();
        assertThat(bucket.tryAcquire(T0)).isEqualTo(Duration.ofMinutes(30));
        assertThat(bucket.tryAcquire(T0.plus(Duration.ofMinutes(30)))).isZero();
        assertThat(bucket.tryAcquire(T0.plus(Duration.ofMinutes(45)))).isEqualTo(Duration.ofMinutes(15));

        // When
        Instant muchLater = T0.plus(Duration.ofDays(3));

        // Then
        assertThat(bucket.tryAcquire(muchLater)).isZero();
        assertThat(bucket.tryAcquire(muchLater)).isZero();
        assertThat(bucket.tryAcquire(muchLater)).isPositive();
    }

    @Test
    @DisplayName("Circuit breaker opens, then allows one trial, then closes")
    void circuitBreakerOpensThenAllowsOneTrialThenCloses() {
        // Given
        MutableClock clock = new MutableClock(T0);
        CircuitBreaker breaker = new CircuitBreaker(3, Duration.ofSeconds(30), clock);

        breaker.onFailure();

        // When
        breaker.onFailure();

        // Then
        assertThat(breaker.state()).isEqualTo(CircuitBreaker.State.CLOSED);

        // When
        breaker.onFailure();

        // Then
        assertThat(breaker.state()).isEqualTo(CircuitBreaker.State.OPEN);
        assertThat(breaker.tryAcquire()).isFalse();

        // When
        clock.advance(Duration.ofSeconds(30));

        // Then
        assertThat(breaker.tryAcquire()).isTrue();  // the single trial
        assertThat(breaker.tryAcquire()).isFalse(); // everyone else waits for it

        // When
        breaker.onFailure();

        // Then
        assertThat(breaker.state()).isEqualTo(CircuitBreaker.State.OPEN);

        // When
        clock.advance(Duration.ofSeconds(30));

        // Then
        assertThat(breaker.tryAcquire()).isTrue();

        // When
        breaker.onSuccess();

        // Then
        assertThat(breaker.state()).isEqualTo(CircuitBreaker.State.CLOSED);

        // When
        breaker.onFailure();
        breaker.onFailure();
        breaker.onSuccess(); // resets the consecutive count
        breaker.onFailure();
        breaker.onFailure();

        // Then
        assertThat(breaker.state()).isEqualTo(CircuitBreaker.State.CLOSED);
    }

    @Test
    @DisplayName("Backoff doubles up to the cap and jitter stays within it")
    void backoffDoublesUpToTheCapAndJitterStaysWithinIt() {
        // Given
        ExponentialBackoff plain = ExponentialBackoff.withoutJitter(Duration.ofSeconds(1), Duration.ofSeconds(10));

        // When / Then
        assertThat(IntStream.rangeClosed(1, 6).mapToObj(plain::delayFor)).containsExactly(
                Duration.ofSeconds(1), Duration.ofSeconds(2), Duration.ofSeconds(4), Duration.ofSeconds(8),
                Duration.ofSeconds(10), Duration.ofSeconds(10));
        assertThat(plain.delayFor(1_000)).isEqualTo(Duration.ofSeconds(10)); // no overflow

        ExponentialBackoff jittered = ExponentialBackoff.withFullJitter(Duration.ofSeconds(1), Duration.ofSeconds(10),
                new SplittableRandom(7));
        for (int attempt = 1; attempt <= 20; attempt++) {
            long ceiling = Math.min(10_000, 1_000L << Math.min(attempt - 1, 20));
            assertThat(jittered.delayFor(attempt).toMillis()).isBetween(0L, ceiling);
        }
    }

    @Test
    @DisplayName("Queue releases scheduled items only when due")
    void queueReleasesScheduledItemsOnlyWhenDue() {
        // Given
        DeliveryQueue queue = new DeliveryQueue();
        Delivery later = delivery(1, Priority.CRITICAL, T0.plusSeconds(60));
        Delivery now = delivery(2, Priority.LOW, T0);
        queue.offer(later);

        // When
        queue.offer(now);

        // Then
        assertThat(queue.poll(T0)).contains(now);
        assertThat(queue.poll(T0)).isEmpty();
        assertThat(queue.poll(T0.plusSeconds(60))).contains(later);
    }

    @Test
    @DisplayName("Weighted round robin shares slots 8:4:2:1")
    void weightedRoundRobinSharesSlotsEightFourTwoOne() {
        // Given
        DeliveryQueue queue = new DeliveryQueue();
        long seq = 0;
        for (Priority priority : Priority.values()) {
            for (int i = 0; i < 20; i++) {
                queue.offer(delivery(++seq, priority, T0));
            }
        }
        Map<Priority, Integer> picked = new EnumMap<>(Priority.class);

        // When
        for (int i = 0; i < 15; i++) {
            picked.merge(queue.poll(T0).orElseThrow().priority(), 1, Integer::sum);
        }

        // Then
        assertThat(picked).containsEntry(Priority.CRITICAL, 8).containsEntry(Priority.HIGH, 4)
                .containsEntry(Priority.NORMAL, 2).containsEntry(Priority.LOW, 1);
    }

    @Test
    @DisplayName("Templates fall back by locale, escape email bodies and require every variable")
    void templatesFallBackByLocaleEscapeEmailAndRequireEveryVariable() {
        // Given
        TemplateEngine engine = new TemplateEngine();
        engine.register(new Template("welcome", Channel.EMAIL, Locale.ENGLISH, "Welcome {{name}}", "<p>Hello {{ name }}</p>"));
        engine.register(new Template("welcome", Channel.EMAIL, Locale.FRENCH, "Bienvenue {{name}}", "<p>Bonjour {{name}}</p>"));
        engine.register(new Template("welcome", Channel.SMS, Locale.ENGLISH, null, "Hello {{name}}"));

        // When / Then
        assertThat(engine.render("welcome", Channel.EMAIL, Locale.CANADA_FRENCH, Map.of("name", "Zoé")).subject())
                .isEqualTo("Bienvenue Zoé");
        assertThat(engine.render("welcome", Channel.EMAIL, Locale.GERMAN, Map.of("name", "Jo")).subject())
                .isEqualTo("Welcome Jo");
        assertThat(engine.render("welcome", Channel.EMAIL, Locale.ENGLISH, Map.of("name", "<script>")).body())
                .isEqualTo("<p>Hello &lt;script&gt;</p>");
        assertThat(engine.render("welcome", Channel.SMS, Locale.ENGLISH, Map.of("name", "<b>")).body())
                .isEqualTo("Hello <b>");
        assertThatThrownBy(() -> engine.render("welcome", Channel.SMS, Locale.ENGLISH, Map.of()))
                .hasMessageContaining("'name'");
        assertThat(engine.has("welcome", Channel.PUSH)).isFalse();
    }

    @Test
    @DisplayName("Quiet hours span midnight in the user's time zone")
    void quietHoursSpanMidnightInTheUsersZone() {
        // Given
        QuietHours night = new QuietHours(LocalTime.of(22, 0), LocalTime.of(7, 0));

        // When / Then
        assertThat(night.contains(LocalTime.of(23, 30))).isTrue();
        assertThat(night.contains(LocalTime.of(6, 59))).isTrue();
        assertThat(night.contains(LocalTime.of(7, 0))).isFalse();
        assertThat(night.contains(LocalTime.of(12, 0))).isFalse();

        ZoneId newYork = ZoneId.of("America/New_York");
        assertThat(night.nextAllowed(Instant.parse("2026-06-02T03:30:00Z"), newYork))
                .isEqualTo(Instant.parse("2026-06-02T11:00:00Z")); // 23:30 -> 07:00 local
        assertThat(night.nextAllowed(Instant.parse("2026-06-02T16:00:00Z"), newYork))
                .isEqualTo(Instant.parse("2026-06-02T16:00:00Z"));
    }

    @Test
    @DisplayName("Fencing token ignores a stale worker's late result")
    void fencingTokenIgnoresAStaleWorkersLateResult() {
        // Given
        Delivery delivery = delivery(1, Priority.NORMAL, T0);

        // When
        int stale = delivery.claim(T0);

        // Then
        assertThat(delivery.claim(T0)).isEqualTo(-1); // already taken

        assertThat(delivery.reclaimIfStuck(T0.plusSeconds(30), T0.plusSeconds(60))).isTrue();

        // When
        int fresh = delivery.claim(T0.plusSeconds(60));

        // Then
        assertThat(delivery.markSent(stale, "p", "old")).isFalse();
        assertThat(delivery.markSent(fresh, "p", "new")).isTrue();
        assertThat(delivery.providerMessageId()).isEqualTo("new");
    }
}
