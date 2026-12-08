package com.lld.chat.model;

import java.time.Instant;

/** One inbox row. {@code lastMessage} is null for a conversation without messages. */
public record ConversationSummary(String conversationId, ConversationType type, String title,
                                  Message lastMessage, int unreadCount, Instant lastActivityAt) {
}
