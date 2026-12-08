package com.lld.chat.event;

import java.time.Instant;

public record MessageEdited(String conversationId, long seq, Instant at, long targetSeq, String text, String editedBy)
        implements ConversationEvent {
}
