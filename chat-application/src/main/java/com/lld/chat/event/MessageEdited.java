package com.lld.chat.event;

import java.time.Instant;

/** {@code text} is the message's current text, or null if the message was deleted after this edit. */
public record MessageEdited(String conversationId, long seq, Instant at, long targetSeq, String text, String editedBy)
        implements ConversationEvent {
}
