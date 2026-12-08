package com.lld.chat.event;

/** At least one of {@code userId}'s devices has received everything up to {@code upToSeq}. */
public record DeliveryReceipt(String conversationId, String userId, long upToSeq) implements ServerEvent {
}
