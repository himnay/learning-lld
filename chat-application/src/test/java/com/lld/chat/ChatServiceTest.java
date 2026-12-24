package com.lld.chat;

import com.lld.chat.client.ChatClient;
import com.lld.chat.event.ConversationEvent;
import com.lld.chat.event.MessagePosted;
import com.lld.chat.event.ReadReceipt;
import com.lld.chat.event.TypingIndicator;
import com.lld.chat.id.SnowflakeIdGenerator;
import com.lld.chat.model.ChatSettings;
import com.lld.chat.model.ConversationSummary;
import com.lld.chat.model.Message;
import com.lld.chat.model.MessagePage;
import com.lld.chat.model.ReceiptStatus;
import com.lld.chat.model.Role;
import com.lld.chat.service.ChatException;
import com.lld.chat.service.ChatService;
import com.lld.chat.service.EventSink;
import com.lld.chat.service.SyncResult;
import com.lld.chat.support.MutableClock;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.entry;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

class ChatServiceTest {

    private MutableClock clock;
    private List<String> notifications;
    private ChatService chat;
    private String alice;
    private String bob;
    private String carol;

    @BeforeEach
    void setUp() {
        clock = new MutableClock(Instant.parse("2026-06-01T09:00:00Z"));
        notifications = Collections.synchronizedList(new ArrayList<>());
        chat = newChat(ChatSettings.defaults());
        alice = chat.registerUser("Alice").id();
        bob = chat.registerUser("Bob").id();
        carol = chat.registerUser("Carol").id();
    }

    private ChatService newChat(ChatSettings settings) {
        return new ChatService(clock, new SnowflakeIdGenerator(1, clock),
                (userId, message) -> notifications.add(userId + ":" + message.text()), settings);
    }

    private ChatClient online(String userId) {
        ChatClient client = new ChatClient(chat, userId, chat.registerDevice(userId, "device"));
        client.connect();
        return client;
    }

    private static List<String> texts(MessagePage page) {
        return page.messages().stream().map(Message::text).toList();
    }

    // ---------- conversations and ordering ----------

    @Test
    @DisplayName("Direct conversation is created once per pair even under concurrency")
    void directConversationIsCreatedOncePerPairEvenUnderConcurrency() {
        // Given
        Set<String> ids = ConcurrentHashMap.newKeySet();
        CountDownLatch start = new CountDownLatch(1);

        // When
        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int i = 0; i < 20; i++) {
                boolean flip = i % 2 == 0;
                pool.submit(() -> {
                    start.await();
                    return ids.add(flip ? chat.createDirectConversation(alice, bob) : chat.createDirectConversation(bob, alice));
                });
            }
            start.countDown();
        }

        // Then
        assertThat(ids).hasSize(1);
        assertThat(chat.members(alice, ids.iterator().next())).containsOnlyKeys(alice, bob);
        assertThatThrownBy(() -> chat.createDirectConversation(alice, alice)).isInstanceOf(ChatException.class);
    }

    @Test
    @DisplayName("Messages get consecutive seqs and reach every device of every member")
    void messagesGetConsecutiveSeqsAndReachEveryDeviceOfEveryMember() {
        // Given
        ChatClient alicePhone = online(alice);
        ChatClient aliceLaptop = online(alice);
        ChatClient bobPhone = online(bob);
        String dm = chat.createDirectConversation(alice, bob); // seq 1-2 are the two joins

        // When
        Message hello = chat.send(alice, dm, "m1", "Hi Bob");
        Message reply = chat.send(bob, dm, "m2", "Hi Alice");

        // Then
        assertThat(hello.seq()).isEqualTo(3);
        assertThat(reply.seq()).isEqualTo(4);
        for (ChatClient device : List.of(alicePhone, aliceLaptop, bobPhone)) {
            assertThat(device.texts(dm)).containsExactly("Hi Bob", "Hi Alice");
        }
        assertThat(notifications).isEmpty();
    }

    @Test
    @DisplayName("Concurrent senders get one total order that every device applies identically")
    void concurrentSendersGetOneTotalOrderThatEveryDeviceAppliesIdentically() {
        // Given
        String group = chat.createGroup(alice, "Team", List.of(bob, carol), true); // seq 1-3
        List<ChatClient> devices = List.of(online(alice), online(bob), online(carol), online(carol));
        String[] senders = {alice, bob, carol};
        CountDownLatch start = new CountDownLatch(1);

        // When
        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int i = 0; i < 200; i++) {
                int n = i;
                pool.submit(() -> {
                    start.await();
                    return chat.send(senders[n % 3], group, "m" + n, "message " + n);
                });
            }
            start.countDown();
        }

        // Then
        List<Message> log = chat.eventsAfter(alice, group, 0, 1_000).stream()
                .filter(MessagePosted.class::isInstance).map(e -> ((MessagePosted) e).message()).toList();
        assertThat(log).extracting(Message::seq).containsExactlyElementsOf(
                java.util.stream.LongStream.rangeClosed(4, 203).boxed().toList()); // gap-free
        List<String> expected = log.stream().map(Message::text).toList();
        for (ChatClient device : devices) {
            assertThat(device.texts(group)).containsExactlyElementsOf(expected);
            assertThat(device.lastApplied(group)).isEqualTo(203);
        }
    }

    // ---------- idempotency ----------

    @Test
    @DisplayName("Retried send with the same client id is stored and delivered once")
    void retriedSendWithTheSameClientIdIsStoredAndDeliveredOnce() {
        // Given
        String dm = chat.createDirectConversation(alice, bob);
        ChatClient bobPhone = online(bob);

        Message first = chat.send(alice, dm, "client-42", "Lunch?");

        // When
        Message retry = chat.send(alice, dm, "client-42", "Lunch?");

        // Then
        assertThat(retry).isEqualTo(first);
        assertThat(chat.history(alice, dm, null, 10).messages()).hasSize(1);
        assertThat(bobPhone.texts(dm)).containsExactly("Lunch?");
    }

    @Test
    @DisplayName("Concurrent retries of one send create one message")
    void concurrentRetriesOfOneSendCreateOneMessage() {
        // Given
        String dm = chat.createDirectConversation(alice, bob);
        Set<Long> seqs = ConcurrentHashMap.newKeySet();
        CountDownLatch start = new CountDownLatch(1);

        // When
        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int i = 0; i < 20; i++) {
                pool.submit(() -> {
                    start.await();
                    return seqs.add(chat.send(alice, dm, "same-id", "only once").seq());
                });
            }
            start.countDown();
        }

        // Then
        assertThat(seqs).containsExactly(3L);
        assertThat(chat.history(bob, dm, null, 10).messages()).hasSize(1);
    }

    // ---------- offline, sync, history ----------

    @Test
    @DisplayName("Offline recipients get a push notification unless they muted the chat")
    void offlineRecipientsGetAPushNotificationUnlessTheyMutedTheChat() {
        // Given
        String dm = chat.createDirectConversation(alice, bob);

        // When
        chat.send(alice, dm, "m1", "Are you there?");
        chat.mute(bob, dm, clock.instant().plus(Duration.ofHours(8)));
        chat.send(alice, dm, "m2", "Hello?");
        clock.advance(Duration.ofHours(9));
        chat.send(alice, dm, "m3", "Ping");

        // Then
        assertThat(notifications).containsExactly(bob + ":Are you there?", bob + ":Ping");
    }

    @Test
    @DisplayName("Reconnecting device syncs what it missed page by page")
    void reconnectingDeviceSyncsWhatItMissedPageByPage() {
        // Given
        String dm = chat.createDirectConversation(alice, bob);
        String bobTablet = chat.registerDevice(bob, "tablet"); // starts at seq 2
        for (int i = 1; i <= 5; i++) {
            chat.send(alice, dm, "m" + i, "message " + i); // seq 3-7 while the tablet is offline
        }

        // When
        SyncResult first = chat.sync(bob, bobTablet, 3);

        // Then
        assertThat(first.events().get(dm)).extracting(ConversationEvent::seq).containsExactly(3L, 4L, 5L);
        assertThat(first.hasMore()).isTrue();
        assertThat(chat.sync(bob, bobTablet, 3).events().get(dm)).hasSize(3); // not acknowledged: same page again

        // When
        chat.ack(bob, bobTablet, dm, 5);
        SyncResult second = chat.sync(bob, bobTablet, 3);

        // Then
        assertThat(second.events().get(dm)).extracting(ConversationEvent::seq).containsExactly(6L, 7L);
        assertThat(second.hasMore()).isFalse();

        // When
        ChatClient tablet = new ChatClient(chat, bob, bobTablet);
        tablet.connect();

        // Then
        assertThat(tablet.texts(dm)).containsExactly("message 4", "message 5"); // seq 6-7; seq 3-5 were acknowledged
        assertThat(chat.sync(bob, bobTablet, 3).events()).isEmpty();
    }

    @Test
    @DisplayName("New device starts at the latest message and pages back through history")
    void newDeviceStartsAtNowAndPagesBackThroughHistory() {
        // Given
        String dm = chat.createDirectConversation(alice, bob);
        for (int i = 1; i <= 25; i++) {
            chat.send(alice, dm, "m" + i, "message " + i); // seq 3-27
        }

        // When
        ChatClient laptop = online(bob);

        // Then
        assertThat(laptop.texts(dm)).isEmpty(); // no backlog flood on a new device

        // When
        MessagePage newest = chat.history(bob, dm, null, 10);
        chat.send(alice, dm, "m26", "brand new"); // must not shift the older pages
        MessagePage older = chat.history(bob, dm, newest.nextBeforeSeq(), 10);
        MessagePage oldest = chat.history(bob, dm, older.nextBeforeSeq(), 10);

        // Then
        assertThat(newest.messages()).extracting(Message::seq).containsExactly(18L, 19L, 20L, 21L, 22L, 23L, 24L, 25L, 26L, 27L);
        assertThat(older.messages()).extracting(Message::seq).startsWith(8L).endsWith(17L);
        assertThat(oldest.messages()).extracting(Message::seq).containsExactly(3L, 4L, 5L, 6L, 7L);
        assertThat(oldest.hasMore()).isFalse();
        assertThat(laptop.texts(dm)).containsExactly("brand new");
    }

    @Test
    @DisplayName("Broken connection is dropped and the device catches up on reconnect")
    void brokenConnectionIsDroppedAndTheDeviceCatchesUpOnReconnect() {
        // Given
        String dm = chat.createDirectConversation(alice, bob);
        String phone = chat.registerDevice(bob, "phone");
        chat.connect(bob, phone, event -> {
            throw new IllegalStateException("socket closed");
        });

        // When
        chat.send(alice, dm, "m1", "first");

        // Then
        assertThat(chat.isOnline(bob)).isFalse();
        assertThat(notifications).containsExactly(bob + ":first"); // the push failed, so fall back to a notification

        // When
        chat.send(alice, dm, "m2", "second");

        ChatClient reconnected = new ChatClient(chat, bob, phone);
        reconnected.connect();

        // Then
        assertThat(reconnected.texts(dm)).containsExactly("first", "second");
    }

    // ---------- receipts, presence, typing ----------

    @Test
    @DisplayName("Read watermark only moves forward and clears unread on every device")
    void readWatermarkOnlyMovesForwardAndClearsUnreadOnEveryDevice() {
        // Given
        String dm = chat.createDirectConversation(alice, bob);
        ChatClient alicePhone = online(alice);
        ChatClient bobPhone = online(bob);
        ChatClient bobLaptop = online(bob);
        chat.send(alice, dm, "m1", "one");   // seq 3
        chat.send(alice, dm, "m2", "two");   // seq 4

        // When
        chat.send(bob, dm, "m3", "mine");    // seq 5

        // Then
        assertThat(chat.unreadCount(bob, dm)).isEqualTo(2); // own messages never count

        // When
        chat.markRead(bob, dm, 4);
        chat.markRead(bob, dm, 3); // an older watermark is ignored

        // Then
        assertThat(chat.unreadCount(bob, dm)).isZero();
        assertThat(chat.receipts(alice, dm, 4)).containsExactly(entry(bob, ReceiptStatus.READ));
        assertThat(alicePhone.signals()).filteredOn(e -> e instanceof ReadReceipt r && r.userId().equals(bob))
                .containsExactly(new ReadReceipt(dm, bob, 4));
        assertThat(bobLaptop.signals()).contains(new ReadReceipt(dm, bob, 4)); // badge cleared on the other device

        // When
        chat.markRead(bob, dm, 999);

        // Then
        assertThat(bobPhone.signals()).contains(new ReadReceipt(dm, bob, 5)); // clamped to the last seq
    }

    @Test
    @DisplayName("Group receipts show delivered and read per member on demand")
    void groupReceiptsShowDeliveredAndReadPerMemberOnDemand() {
        // Given
        String group = chat.createGroup(alice, "Trip", List.of(bob, carol), true); // seq 1-3
        ChatClient alicePhone = online(alice);
        online(bob); // carol stays offline

        // When
        Message plan = chat.send(alice, group, "m1", "Flights booked");

        // Then
        assertThat(chat.receipts(alice, group, plan.seq()))
                .containsExactly(entry(bob, ReceiptStatus.DELIVERED), entry(carol, ReceiptStatus.SENT));

        // When
        chat.markRead(carol, group, plan.seq());

        // Then
        assertThat(chat.receipts(alice, group, plan.seq()))
                .containsExactly(entry(bob, ReceiptStatus.DELIVERED), entry(carol, ReceiptStatus.READ));
        assertThat(alicePhone.signals()).noneMatch(ReadReceipt.class::isInstance); // no N x N receipt fan-out in groups
    }

    @Test
    @DisplayName("Presence follows devices and records last seen")
    void presenceFollowsDevicesAndRecordsLastSeen() {
        // Given
        String phone = chat.registerDevice(alice, "phone");
        String laptop = chat.registerDevice(alice, "laptop");
        EventSink phoneSocket = event -> { };
        EventSink laptopSocket = event -> { };
        chat.connect(alice, phone, phoneSocket);
        chat.connect(alice, laptop, laptopSocket);

        // When
        chat.disconnect(alice, phone, phoneSocket);

        // Then
        assertThat(chat.isOnline(alice)).isTrue();
        assertThat(chat.lastSeen(alice)).isEmpty();

        // When
        clock.advance(Duration.ofMinutes(5));
        chat.disconnect(alice, laptop, laptopSocket);

        // Then
        assertThat(chat.isOnline(alice)).isFalse();
        assertThat(chat.lastSeen(alice)).contains(clock.instant());
    }

    @Test
    @DisplayName("Closing an old connection late does not cut off the new one")
    void lateCloseOfAnOldConnectionKeepsTheNewOne() {
        // Given
        String phone = chat.registerDevice(alice, "phone");
        EventSink onWifi = event -> { };
        EventSink onMobileData = event -> { };
        chat.connect(alice, phone, onWifi);
        chat.connect(alice, phone, onMobileData);

        // When
        chat.disconnect(alice, phone, onWifi); // the server notices the dead wifi socket only now

        // Then
        assertThat(chat.isOnline(alice)).isTrue();
    }

    @Test
    @DisplayName("Typing indicators are throttled and never stored")
    void typingIndicatorsAreThrottledAndNeverStored() {
        // Given
        String dm = chat.createDirectConversation(alice, bob);
        ChatClient bobPhone = online(bob);

        // When / Then
        assertThat(chat.typing(alice, dm)).isTrue();
        assertThat(chat.typing(alice, dm)).isFalse();

        // When
        clock.advance(Duration.ofSeconds(3));

        // Then
        assertThat(chat.typing(alice, dm)).isTrue();

        assertThat(bobPhone.signals()).filteredOn(TypingIndicator.class::isInstance).hasSize(2);
        assertThat(chat.eventsAfter(bob, dm, 0, 100)).hasSize(2); // only the two joins are in the log
    }

    // ---------- edit and delete ----------

    @Test
    @DisplayName("Sender can edit within the window and everyone sees the latest text")
    void senderCanEditWithinTheWindowAndEveryoneSeesTheLatestText() {
        // Given
        String dm = chat.createDirectConversation(alice, bob);
        ChatClient bobPhone = online(bob);
        Message message = chat.send(alice, dm, "m1", "See you at 5");

        clock.advance(Duration.ofMinutes(10));

        // When
        Message edited = chat.edit(alice, dm, message.seq(), "See you at 6");

        // Then
        assertThat(edited.edited()).isTrue();
        assertThat(bobPhone.texts(dm)).containsExactly("See you at 6");
        assertThat(texts(chat.history(bob, dm, null, 10))).containsExactly("See you at 6");
        assertThatThrownBy(() -> chat.edit(bob, dm, message.seq(), "hijack")).hasMessageContaining("Only the sender");

        // When
        clock.advance(Duration.ofMinutes(6));

        // Then
        assertThatThrownBy(() -> chat.edit(alice, dm, message.seq(), "See you at 7")).hasMessageContaining("Edit window");
    }

    @Test
    @DisplayName("Delete for everyone leaves a tombstone and scrubs the text from the log")
    void deleteForEveryoneLeavesATombstoneAndScrubsTheTextFromTheLog() {
        // Given
        String dm = chat.createDirectConversation(alice, bob);
        ChatClient bobPhone = online(bob);
        String bobTablet = chat.registerDevice(bob, "tablet"); // offline, catches up later
        Message secret = chat.send(alice, dm, "m1", "the door code is 4321");
        Message other = chat.send(alice, dm, "m2", "ignore that");

        // When / Then
        assertThat(chat.delete(alice, dm, secret.seq())).isTrue();
        assertThat(chat.delete(alice, dm, secret.seq())).isFalse(); // already deleted

        assertThat(bobPhone.texts(dm)).containsExactly("<deleted>", "ignore that");

        // When
        List<ConversationEvent> catchUp = chat.sync(bob, bobTablet, 100).events().get(dm);

        // Then
        assertThat(catchUp).hasSize(3).noneMatch(event -> event.toString().contains("4321"));
        assertThatThrownBy(() -> chat.delete(bob, dm, other.seq())).hasMessageContaining("Only the sender");
    }

    @Test
    @DisplayName("Deleting an edited message also scrubs the text of its edits")
    void deletingAnEditedMessageAlsoScrubsItsEdits() {
        // Given
        String dm = chat.createDirectConversation(alice, bob);
        ChatClient bobPhone = online(bob);
        ChatClient bobTablet = online(bob); // sees the first version, then goes offline
        Message message = chat.send(alice, dm, "m1", "see you at the door");
        bobTablet.disconnect();
        chat.edit(alice, dm, message.seq(), "the door code is 4321");
        chat.edit(alice, dm, message.seq(), "ask me for the code");

        // When / Then
        assertThat(chat.eventsAfter(bob, dm, 0, 100)).noneMatch(event -> event.toString().contains("4321")); // edited away
        assertThat(chat.delete(alice, dm, message.seq())).isTrue();
        assertThat(chat.eventsAfter(bob, dm, 0, 100)).noneMatch(event -> event.toString().contains("the code"));

        // When
        bobTablet.connect();

        // Then
        assertThat(bobTablet.texts(dm)).isEqualTo(bobPhone.texts(dm)).containsExactly("<deleted>");
    }

    @Test
    @DisplayName("Group admins can delete any message while senders have a time limit")
    void groupAdminsCanDeleteAnyMessageWhileSendersHaveATimeLimit() {
        // Given
        String group = chat.createGroup(alice, "Club", List.of(bob, carol), true);
        Message spam = chat.send(bob, group, "s1", "cheap followers here");
        Message hello = chat.send(carol, group, "c1", "hello");

        // When
        clock.advance(Duration.ofHours(49));

        // Then
        assertThatThrownBy(() -> chat.delete(carol, group, hello.seq())).hasMessageContaining("Delete window");
        assertThatThrownBy(() -> chat.delete(bob, group, hello.seq())).hasMessageContaining("Only the sender or a group admin");
        assertThat(chat.delete(alice, group, spam.seq())).isTrue();
    }

    // ---------- groups ----------

    @Test
    @DisplayName("New members see old history only when the group allows it")
    void newMembersSeeOldHistoryOnlyWhenTheGroupAllowsIt() {
        // Given
        String open = chat.createGroup(alice, "Open", List.of(bob), true);
        String closed = chat.createGroup(alice, "Closed", List.of(bob), false);

        // When
        for (String group : List.of(open, closed)) {
            chat.send(alice, group, "old", "before you joined");
            chat.addMember(alice, group, carol);
            chat.send(bob, group, "new", "welcome");
        }

        // Then
        assertThat(texts(chat.history(carol, open, null, 10))).containsExactly("before you joined", "welcome");
        assertThat(texts(chat.history(carol, closed, null, 10))).containsExactly("welcome");
        assertThat(chat.unreadCount(carol, open)).isEqualTo(1); // nothing from before joining counts as unread

        // When
        String dave = chat.registerUser("Dave").id();

        // Then
        assertThatThrownBy(() -> chat.addMember(bob, open, dave)).hasMessageContaining("Only admins");
    }

    @Test
    @DisplayName("Removed members stop receiving but keep history up to their removal")
    void removedMembersStopReceivingButKeepHistoryUpToTheirRemoval() {
        // Given
        String group = chat.createGroup(alice, "Project", List.of(bob, carol), true);
        ChatClient carolPhone = online(carol);
        chat.send(alice, group, "m1", "kickoff");

        // When
        chat.removeMember(alice, group, carol);
        chat.send(alice, group, "m2", "plans without carol");

        // Then
        assertThat(carolPhone.texts(group)).containsExactly("kickoff");
        assertThat(texts(chat.history(carol, group, null, 10))).containsExactly("kickoff");
        assertThatThrownBy(() -> chat.send(carol, group, "m3", "hello?")).hasMessageContaining("not a member");
        assertThat(chat.conversations(carol)).isEmpty();

        // When
        String newPhone = chat.registerDevice(carol, "new phone");

        // Then
        assertThat(chat.sync(carol, newPhone, 100).events()).isEmpty(); // a new device does not replay old groups
    }

    @Test
    @DisplayName("A member who is removed and added again starts at the new join")
    void rejoiningMemberSkipsWhatHappenedWhileAway() {
        // Given
        String group = chat.createGroup(alice, "Closed", List.of(bob, carol), false);
        ChatClient carolPhone = online(carol);
        chat.send(alice, group, "m1", "kickoff");
        chat.removeMember(alice, group, carol);
        chat.send(alice, group, "m2", "while carol was away");

        // When
        assertTimeoutPreemptively(Duration.ofSeconds(5), () -> chat.addMember(alice, group, carol));
        chat.send(alice, group, "m3", "welcome back");

        // Then
        assertThat(carolPhone.texts(group)).containsExactly("kickoff", "welcome back");
        assertThat(chat.unreadCount(carol, group)).isEqualTo(1); // not a message from the time away
    }

    @Test
    @DisplayName("When the last admin leaves, the longest-standing member is promoted")
    void whenTheLastAdminLeavesTheLongestStandingMemberIsPromoted() {
        // Given
        String group = chat.createGroup(alice, "Book club", List.of(bob, carol), true);

        // When
        chat.leave(alice, group);

        // Then
        assertThat(chat.members(bob, group)).containsExactly(entry(bob, Role.ADMIN), entry(carol, Role.MEMBER));
    }

    @Test
    @DisplayName("Group size is capped")
    void groupSizeIsCapped() {
        // Given
        chat = newChat(ChatSettings.defaults().withMaxGroupSize(3));
        String a = chat.registerUser("A").id();
        String b = chat.registerUser("B").id();
        String c = chat.registerUser("C").id();
        String d = chat.registerUser("D").id();

        // When / Then
        assertThatThrownBy(() -> chat.createGroup(a, "Too big", List.of(b, c, d), true)).hasMessageContaining("at most 3");

        // When
        String group = chat.createGroup(a, "Fits", List.of(b, c), true);

        // Then
        assertThatThrownBy(() -> chat.addMember(a, group, d)).hasMessageContaining("at most 3");
    }

    // ---------- safety and validation ----------

    @Test
    @DisplayName("Blocking stops direct messages without revealing the block")
    void blockingStopsDirectMessagesWithoutRevealingTheBlock() {
        // Given
        String dm = chat.createDirectConversation(alice, bob);
        chat.block(bob, alice);

        // When / Then
        assertThatThrownBy(() -> chat.send(alice, dm, "m1", "hi")).hasMessage("Message could not be delivered");
        assertThatThrownBy(() -> chat.send(bob, dm, "m2", "hi")).hasMessageContaining("Unblock");

        // When
        chat.unblock(bob, alice);

        // Then
        assertThat(chat.send(alice, dm, "m3", "sorry").seq()).isEqualTo(3);
    }

    @Test
    @DisplayName("Rejects invalid messages and outsiders")
    void rejectsInvalidMessagesAndOutsiders() {
        // Given
        String dm = chat.createDirectConversation(alice, bob);

        // When / Then
        assertThatThrownBy(() -> chat.send(alice, dm, "m1", "   ")).hasMessageContaining("blank");
        assertThatThrownBy(() -> chat.send(alice, dm, "m2", "x".repeat(4_097))).hasMessageContaining("longer than 4096");
        assertThat(chat.send(alice, dm, "m3", "😀".repeat(4_096)).seq()).isEqualTo(3); // emoji count once
        assertThatThrownBy(() -> chat.send(carol, dm, "m4", "hi")).hasMessageContaining("not a member");
        assertThatThrownBy(() -> chat.history(carol, dm, null, 10)).isInstanceOf(ChatException.class);
        assertThatThrownBy(() -> chat.leave(alice, dm)).hasMessageContaining("Not a group");
    }

    // ---------- inbox ----------

    @Test
    @DisplayName("Inbox is ordered by latest activity with unread counts")
    void inboxIsOrderedByLatestActivityWithUnreadCounts() {
        // Given
        String dm = chat.createDirectConversation(alice, bob);
        clock.advance(Duration.ofMinutes(1));
        String team = chat.createGroup(carol, "Team", List.of(alice), true);
        clock.advance(Duration.ofMinutes(1));
        chat.send(bob, dm, "m1", "ping");

        // When
        List<ConversationSummary> inbox = chat.conversations(alice);

        // Then
        assertThat(inbox).extracting(ConversationSummary::title).containsExactly("Bob", "Team");
        assertThat(inbox.getFirst().unreadCount()).isEqualTo(1);
        assertThat(inbox.getFirst().lastMessage().text()).isEqualTo("ping");
        assertThat(inbox.get(1).lastMessage()).isNull();

        // When
        clock.advance(Duration.ofMinutes(1));
        chat.send(carol, team, "m2", "standup?");

        // Then
        assertThat(chat.conversations(alice)).extracting(ConversationSummary::title).containsExactly("Team", "Bob");
    }
}
