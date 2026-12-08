package com.lld.chat.event;

import java.time.Instant;

public record MemberJoined(String conversationId, long seq, Instant at, String userId, String addedBy)
        implements ConversationEvent {
}
