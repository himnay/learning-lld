package com.lld.chat.event;

import com.lld.chat.model.Message;

import java.time.Instant;

/** The log keeps the message's current snapshot here, so late readers never see edited-away or deleted text. */
public record MessagePosted(String conversationId, long seq, Instant at, Message message) implements ConversationEvent {
}
