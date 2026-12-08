package com.lld.chat;

import com.lld.chat.client.ChatClient;
import com.lld.chat.event.DeliveryReceipt;
import com.lld.chat.event.ReadReceipt;
import com.lld.chat.event.TypingIndicator;
import com.lld.chat.id.SnowflakeIdGenerator;
import com.lld.chat.model.ChatSettings;
import com.lld.chat.model.ConversationSummary;
import com.lld.chat.model.Message;
import com.lld.chat.service.ChatException;
import com.lld.chat.service.ChatService;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class ChatApplicationDemo {

    public static void main(String[] args) {
        DemoClock clock = new DemoClock(Instant.parse("2026-06-01T18:00:00Z"));
        ChatService chat = new ChatService(clock, new SnowflakeIdGenerator(1, clock),
                (userId, message) -> System.out.println("   [push notification to " + userId + "] " + message.text()),
                ChatSettings.defaults());

        String asha = chat.registerUser("Asha").id();
        String bilal = chat.registerUser("Bilal").id();
        String chen = chat.registerUser("Chen").id();
        ChatClient ashaPhone = online(chat, asha, "phone");
        ChatClient ashaLaptop = online(chat, asha, "laptop");
        ChatClient bilalPhone = online(chat, bilal, "phone");
        String chenPhone = chat.registerDevice(chen, "phone"); // offline for now

        section("1. Direct chat: one order for every device, receipts flow back");
        String dm = chat.createDirectConversation(asha, bilal);
        Message hello = chat.send(asha, dm, "a-1", "Dinner on Friday?");
        chat.send(bilal, dm, "b-1", "Yes! 8pm?");
        System.out.println("   Asha's laptop sees: " + ashaLaptop.texts(dm));
        chat.markRead(bilal, dm, hello.seq());
        System.out.println("   Asha's receipts:    " + chat.receipts(asha, dm, hello.seq()));
        System.out.println("   Asha's phone got:   " + ashaPhone.signals().stream().filter(ReadReceipt.class::isInstance).toList()
                + " and " + ashaPhone.signals().stream().filter(DeliveryReceipt.class::isInstance).count() + " delivery receipt(s)");

        section("2. Flaky network: the phone retries the same send, the server stores it once");
        Message first = chat.send(asha, dm, "a-2", "8pm works");
        Message retry = chat.send(asha, dm, "a-2", "8pm works");
        System.out.println("   same message? " + first.equals(retry) + ", Bilal sees: " + bilalPhone.texts(dm));

        section("3. Group with hidden history; Chen is offline and gets a push notification");
        String trip = chat.createGroup(asha, "Weekend trip", List.of(bilal), false);
        chat.send(asha, trip, "a-3", "Old planning notes");
        chat.addMember(asha, trip, chen);
        chat.send(bilal, trip, "b-2", "Welcome Chen! Train at 9");

        section("4. Chen comes online: sync delivers only what Chen may see");
        ChatClient chenClient = new ChatClient(chat, chen, chenPhone);
        chenClient.connect();
        System.out.println("   Chen sees: " + chenClient.texts(trip));

        section("5. Edit within 15 minutes, delete for everyone (tombstone)");
        Message typo = chat.send(bilal, trip, "b-3", "Train at 10");
        clock.advance(Duration.ofMinutes(2));
        chat.edit(bilal, trip, typo.seq(), "Train at 9:30");
        Message oops = chat.send(asha, trip, "a-4", "my door code is 4321");
        chat.delete(asha, trip, oops.seq());
        System.out.println("   Chen sees: " + chenClient.texts(trip));
        clock.advance(Duration.ofMinutes(20));
        try {
            chat.edit(bilal, trip, typo.seq(), "Train at 11");
        } catch (ChatException e) {
            System.out.println("   late edit rejected: " + e.getMessage());
        }

        section("6. Typing indicators are throttled and never stored");
        System.out.println("   typing accepted: " + chat.typing(asha, trip) + ", again at once: " + chat.typing(asha, trip));
        System.out.println("   Chen got " + chenClient.signals().stream().filter(TypingIndicator.class::isInstance).count()
                + " typing signal(s)");

        section("7. 300 messages from three people at once: identical order on every device");
        String[] senders = {asha, bilal, chen};
        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int i = 0; i < 300; i++) {
                int n = i;
                pool.submit(() -> chat.send(senders[n % 3], trip, "burst-" + n, "burst " + n));
            }
        }
        List<List<String>> views = List.of(bursts(ashaPhone, trip), bursts(ashaLaptop, trip), bursts(bilalPhone, trip),
                bursts(chenClient, trip));
        System.out.println("   all 4 devices hold " + views.getFirst().size() + " burst messages in the same order: "
                + (views.stream().distinct().count() == 1));
        System.out.println("   out-of-order pushes repaired by gap fills: Asha's phone " + ashaPhone.gapsFilled()
                + ", Chen's phone " + chenClient.gapsFilled());

        section("8. Asha's inbox");
        for (ConversationSummary row : chat.conversations(asha)) {
            System.out.println("   " + row.title() + " | unread " + row.unreadCount() + " | last: "
                    + (row.lastMessage() == null ? "-" : row.lastMessage().deleted() ? "<deleted>" : row.lastMessage().text()));
        }
    }

    private static List<String> bursts(ChatClient device, String conversationId) {
        return device.texts(conversationId).stream().filter(text -> text.startsWith("burst")).toList();
    }

    private static ChatClient online(ChatService chat, String userId, String deviceName) {
        ChatClient client = new ChatClient(chat, userId, chat.registerDevice(userId, deviceName));
        client.connect();
        return client;
    }

    private static void section(String title) {
        System.out.println();
        System.out.println(title);
    }

    /** Settable clock so the demo can jump past the edit window. */
    private static final class DemoClock extends Clock {
        private volatile Instant now;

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
}
