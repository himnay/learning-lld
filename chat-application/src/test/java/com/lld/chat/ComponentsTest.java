package com.lld.chat;

import com.lld.chat.client.ChatClient;
import com.lld.chat.event.ConversationEvent;
import com.lld.chat.id.SnowflakeIdGenerator;
import com.lld.chat.model.ChatSettings;
import com.lld.chat.service.ChatService;
import com.lld.chat.service.OfflineNotifier;
import com.lld.chat.support.MutableClock;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ComponentsTest {

    private final MutableClock clock = new MutableClock(Instant.parse("2026-06-01T09:00:00Z"));

    @Test
    @DisplayName("Snowflake ids keep increasing when the clock stands still or jumps back")
    void snowflakeIdsKeepIncreasingWhenTheClockStandsStillOrJumpsBack() {
        // Given
        SnowflakeIdGenerator ids = new SnowflakeIdGenerator(7, clock);

        // When
        long first = ids.nextId();
        long previous = first;
        for (int i = 0; i < 10_000; i++) { // more than 4,096 ids in one frozen millisecond
            long next = ids.nextId();
            assertThat(next).isGreaterThan(previous);
            previous = next;
        }
        clock.advance(Duration.ofSeconds(-5)); // NTP correction moves the clock back

        // Then
        assertThat(ids.nextId()).isGreaterThan(previous);

        assertThat(SnowflakeIdGenerator.instantOf(first)).isEqualTo(Instant.parse("2026-06-01T09:00:00Z"));
        assertThat(SnowflakeIdGenerator.nodeOf(previous)).isEqualTo(7);
        assertThatThrownBy(() -> new SnowflakeIdGenerator(1024, clock)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("Snowflake ids are unique across threads")
    void snowflakeIdsAreUniqueAcrossThreads() {
        // Given
        SnowflakeIdGenerator ids = new SnowflakeIdGenerator(1, clock);
        Set<Long> seen = ConcurrentHashMap.newKeySet();

        // When
        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int t = 0; t < 8; t++) {
                pool.submit(() -> {
                    for (int i = 0; i < 5_000; i++) {
                        seen.add(ids.nextId());
                    }
                });
            }
        }

        // Then
        assertThat(seen).hasSize(40_000);
    }

    @Test
    @DisplayName("Client reorders late events, fills gaps and drops duplicates")
    void clientReordersLateEventsFillsGapsAndDropsDuplicates() {
        // Given
        ChatService chat = new ChatService(clock, new SnowflakeIdGenerator(1, clock), OfflineNotifier.none(),
                ChatSettings.defaults());
        String alice = chat.registerUser("Alice").id();
        String bob = chat.registerUser("Bob").id();
        String dm = chat.createDirectConversation(alice, bob);
        String bobPhone = chat.registerDevice(bob, "phone"); // registered, not connected: nothing is pushed
        chat.send(alice, dm, "m1", "one");
        chat.send(alice, dm, "m2", "two");
        chat.send(alice, dm, "m3", "three");
        List<ConversationEvent> log = chat.eventsAfter(bob, dm, 0, 10); // seq 1..5

        ChatClient client = new ChatClient(chat, bob, bobPhone);

        // When
        client.push(log.get(4)); // seq 5 arrives first: seq 3 and 4 are missing
        client.push(log.get(2)); // seq 3 arrives late
        client.push(log.get(3)); // seq 4 arrives late

        // Then
        assertThat(client.texts(dm)).containsExactly("one", "two", "three");
        assertThat(client.gapsFilled()).isEqualTo(1);
        assertThat(client.duplicatesIgnored()).isEqualTo(2);
        assertThat(chat.syncPosition(bob, bobPhone, dm)).isEqualTo(5); // applied events were acknowledged
    }
}
