package com.lld.chat.event;

/** Everything the server pushes to a connected device. Sealed, so clients must handle every kind. */
public sealed interface ServerEvent permits ConversationEvent, ReadReceipt, DeliveryReceipt, TypingIndicator {
    String conversationId();
}
