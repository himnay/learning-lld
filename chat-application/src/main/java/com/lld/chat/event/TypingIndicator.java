package com.lld.chat.event;

import java.time.Instant;

/** Ephemeral: pushed to online devices only, never stored or synced. */
public record TypingIndicator(String conversationId, String userId, Instant at) implements ServerEvent {
}
