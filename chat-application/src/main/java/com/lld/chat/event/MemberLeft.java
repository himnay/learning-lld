package com.lld.chat.event;

import java.time.Instant;

/** {@code removedBy} equals {@code userId} when the member left on their own. */
public record MemberLeft(String conversationId, long seq, Instant at, String userId, String removedBy)
        implements ConversationEvent {
}
