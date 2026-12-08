package com.lld.chat.event;

/** {@code userId} has read everything up to and including {@code upToSeq}. Ephemeral: not in the log. */
public record ReadReceipt(String conversationId, String userId, long upToSeq) implements ServerEvent {
}
