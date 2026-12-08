package com.lld.chat.event;

import java.time.Instant;

public record MessageDeleted(String conversationId, long seq, Instant at, long targetSeq, String deletedBy)
        implements ConversationEvent {
}
