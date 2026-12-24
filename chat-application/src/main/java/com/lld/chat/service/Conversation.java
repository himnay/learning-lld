package com.lld.chat.service;

import com.lld.chat.event.ConversationEvent;
import com.lld.chat.event.MessageEdited;
import com.lld.chat.event.MessagePosted;
import com.lld.chat.model.ConversationType;
import com.lld.chat.model.Message;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.locks.ReentrantLock;

/**
 * One conversation's state: its append-only event log (index = seq - 1), members, read and delivery
 * watermarks and the client-message-id index. Every method must be called with {@link #lock} held.
 */
final class Conversation {

    final String id;
    final ConversationType type;
    final String name;
    final boolean historyVisibleToNewMembers;
    final ReentrantLock lock = new ReentrantLock();

    private final List<ConversationEvent> log = new ArrayList<>();
    private final Map<String, Membership> members = new LinkedHashMap<>();
    private final Map<String, Long> seqByClientMessageId = new HashMap<>();
    private final Map<String, Long> readUpTo = new HashMap<>();
    private final Map<String, Long> deliveredUpTo = new HashMap<>();
    private Instant lastActivityAt;

    Conversation(String id, ConversationType type, String name, boolean historyVisibleToNewMembers, Instant createdAt) {
        this.id = id;
        this.type = type;
        this.name = name;
        this.historyVisibleToNewMembers = historyVisibleToNewMembers;
        this.lastActivityAt = createdAt;
    }

    long lastSeq() {
        return log.size();
    }

    long nextSeq() {
        return log.size() + 1L;
    }

    void append(ConversationEvent event) {
        if (event.seq() != nextSeq()) {
            throw new IllegalStateException("Expected seq " + nextSeq() + " but got " + event.seq());
        }
        log.add(event);
        lastActivityAt = event.at();
    }

    /** Events with fromExclusive < seq <= toInclusive. */
    List<ConversationEvent> events(long fromExclusive, long toInclusive) {
        return List.copyOf(log.subList((int) fromExclusive, (int) toInclusive));
    }

    /** The message posted at {@code seq}, or null if that event is not a message. */
    Message message(long seq) {
        if (seq < 1 || seq > log.size()) {
            return null;
        }
        return log.get((int) seq - 1) instanceof MessagePosted posted ? posted.message() : null;
    }

    /**
     * Rewrites every log entry that holds this message's text: the original and its earlier edits. Later
     * readers get only the current version, or no text at all once the message is deleted.
     */
    void replaceMessage(Message updated) {
        for (int i = (int) updated.seq() - 1; i < log.size(); i++) {
            switch (log.get(i)) {
                case MessagePosted posted when posted.seq() == updated.seq() ->
                        log.set(i, new MessagePosted(id, posted.seq(), posted.at(), updated));
                case MessageEdited edit when edit.targetSeq() == updated.seq() ->
                        log.set(i, new MessageEdited(id, edit.seq(), edit.at(), edit.targetSeq(), updated.text(), edit.editedBy()));
                default -> { }
            }
        }
    }

    Long seqForClientMessageId(String key) {
        return seqByClientMessageId.get(key);
    }

    void rememberClientMessageId(String key, long seq) {
        seqByClientMessageId.put(key, seq);
    }

    Membership membership(String userId) {
        return members.get(userId);
    }

    Membership activeMember(String userId) {
        Membership membership = members.get(userId);
        return membership != null && membership.active() ? membership : null;
    }

    void putMember(Membership membership) {
        members.put(membership.userId, membership);
    }

    List<Membership> activeMembers() {
        return members.values().stream().filter(Membership::active).toList();
    }

    List<String> activeMemberIds() {
        return activeMembers().stream().map(m -> m.userId).toList();
    }

    String otherMember(String userId) {
        return members.keySet().stream().filter(member -> !member.equals(userId)).findFirst().orElseThrow();
    }

    /** Never before the join: someone who was removed and added again starts afresh. */
    long readUpTo(Membership member) {
        return Math.max(member.joinedSeq, readUpTo.getOrDefault(member.userId, 0L));
    }

    void setReadUpTo(String userId, long seq) {
        readUpTo.put(userId, seq);
    }

    long deliveredUpTo(Membership member) {
        return Math.max(member.joinedSeq, deliveredUpTo.getOrDefault(member.userId, 0L));
    }

    void setDeliveredUpTo(String userId, long seq) {
        deliveredUpTo.put(userId, seq);
    }

    Instant lastActivityAt() {
        return lastActivityAt;
    }
}
