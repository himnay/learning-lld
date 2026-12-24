package com.lld.chat.client;

import com.lld.chat.event.ConversationEvent;
import com.lld.chat.event.DeliveryReceipt;
import com.lld.chat.event.MemberJoined;
import com.lld.chat.event.MemberLeft;
import com.lld.chat.event.MessageDeleted;
import com.lld.chat.event.MessageEdited;
import com.lld.chat.event.MessagePosted;
import com.lld.chat.event.ReadReceipt;
import com.lld.chat.event.ServerEvent;
import com.lld.chat.event.TypingIndicator;
import com.lld.chat.model.Message;
import com.lld.chat.service.ChatService;
import com.lld.chat.service.EventSink;
import com.lld.chat.service.SyncResult;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Reference device: what a phone or browser does with server events. Pushed events may arrive twice or out
 * of order, so the client applies them strictly in seq order: duplicates (seq already applied) are dropped,
 * early arrivals wait in a buffer, and a gap is filled by asking the server for the missing range.
 */
public final class ChatClient implements EventSink {

    private static final int PAGE = 100;

    private final ChatService service;
    private final String userId;
    private final String deviceId;
    private final Map<String, Long> applied = new HashMap<>();
    private final Map<String, TreeMap<Long, ConversationEvent>> pending = new HashMap<>();
    private final Map<String, TreeMap<Long, Message>> messages = new HashMap<>();
    /** Receipts and typing signals are recorded without the client lock (see {@link #push}). */
    private final List<ServerEvent> signals = new CopyOnWriteArrayList<>();
    private int duplicatesIgnored;
    private int gapsFilled;

    public ChatClient(ChatService service, String userId, String deviceId) {
        this.service = service;
        this.userId = userId;
        this.deviceId = deviceId;
    }

    /** Connect first, then sync: an event sent in between arrives twice at worst and is de-duplicated. */
    public void connect() {
        service.connect(userId, deviceId, this);
        SyncResult page;
        do {
            page = service.sync(userId, deviceId, PAGE);
            page.events().values().forEach(events -> events.forEach(this::push));
        } while (page.hasMore() && !page.events().isEmpty());
    }

    public void disconnect() {
        service.disconnect(userId, deviceId, this);
    }

    @Override
    public void push(ServerEvent event) {
        switch (event) {
            case ConversationEvent e -> receive(e);
            // receipts can be pushed while another client holds its own lock (A acks -> receipt to B while
            // B acks -> receipt to A), so recording them must not take this client's lock
            case ReadReceipt r -> signals.add(r);
            case DeliveryReceipt d -> signals.add(d);
            case TypingIndicator t -> signals.add(t);
        }
    }

    private synchronized void receive(ConversationEvent event) {
        String conversationId = event.conversationId();
        long last = applied.computeIfAbsent(conversationId, id -> service.syncPosition(userId, deviceId, id));
        if (event.seq() <= last) {
            duplicatesIgnored++;
            return;
        }
        TreeMap<Long, ConversationEvent> buffer = pending.computeIfAbsent(conversationId, id -> new TreeMap<>());
        buffer.put(event.seq(), event);
        drain(conversationId);
        if (!buffer.isEmpty()) {
            gapsFilled++; // something is missing before the buffered events: fetch the range, page by page
        }
        while (!buffer.isEmpty()) {
            List<ConversationEvent> missing = service.eventsAfter(userId, conversationId, applied.get(conversationId), PAGE);
            if (missing.isEmpty()) {
                break;
            }
            // a jump means the skipped range is hidden from this user (removed, then added again): start after it
            applied.merge(conversationId, missing.getFirst().seq() - 1, Math::max);
            missing.forEach(e -> buffer.putIfAbsent(e.seq(), e));
            drain(conversationId);
        }
    }

    private void drain(String conversationId) {
        TreeMap<Long, ConversationEvent> buffer = pending.get(conversationId);
        long before = applied.get(conversationId);
        long last = before;
        while (!buffer.isEmpty() && buffer.firstKey() <= last + 1) {
            ConversationEvent next = buffer.pollFirstEntry().getValue();
            if (next.seq() <= last) {
                duplicatesIgnored++;
                continue;
            }
            apply(next);
            last = next.seq();
        }
        applied.put(conversationId, last);
        if (last > before) {
            service.ack(userId, deviceId, conversationId, last);
        }
    }

    private void apply(ConversationEvent event) {
        TreeMap<Long, Message> conversation = messages.computeIfAbsent(event.conversationId(), id -> new TreeMap<>());
        switch (event) {
            case MessagePosted posted -> conversation.put(posted.seq(), posted.message());
            case MessageEdited edited -> conversation.computeIfPresent(edited.targetSeq(),
                    (seq, message) -> message.deleted() || edited.text() == null // deleted since: nothing to show
                            ? message : message.withText(edited.text(), edited.at()));
            case MessageDeleted deleted -> conversation.computeIfPresent(deleted.targetSeq(),
                    (seq, message) -> message.asDeleted());
            case MemberJoined joined -> { }
            case MemberLeft left -> { }
        }
    }

    public synchronized List<Message> messages(String conversationId) {
        return List.copyOf(messages.getOrDefault(conversationId, new TreeMap<>()).values());
    }

    /** Message texts in order, with "<deleted>" for tombstones. */
    public synchronized List<String> texts(String conversationId) {
        return messages(conversationId).stream().map(m -> m.deleted() ? "<deleted>" : m.text()).toList();
    }

    public synchronized long lastApplied(String conversationId) {
        return applied.getOrDefault(conversationId, 0L);
    }

    public List<ServerEvent> signals() {
        return List.copyOf(signals);
    }

    public synchronized int duplicatesIgnored() {
        return duplicatesIgnored;
    }

    public synchronized int gapsFilled() {
        return gapsFilled;
    }
}
