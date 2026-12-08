package com.lld.chat.model;

import java.time.Instant;
import java.util.Objects;

/**
 * Current snapshot of a message. {@code seq} is its position in the conversation (the total order every
 * device agrees on); {@code id} is a globally unique, roughly time-ordered Snowflake id. A deleted message
 * keeps its place and metadata but loses its text (tombstone).
 */
public record Message(long id, String conversationId, long seq, String senderId, String clientMessageId,
                      String text, Instant sentAt, Instant editedAt, boolean deleted) {

    public Message {
        Objects.requireNonNull(conversationId, "conversationId");
        Objects.requireNonNull(senderId, "senderId");
        Objects.requireNonNull(clientMessageId, "clientMessageId");
        Objects.requireNonNull(sentAt, "sentAt");
        if (deleted != (text == null)) {
            throw new IllegalArgumentException("A message has text exactly when it is not deleted");
        }
    }

    public Message withText(String newText, Instant at) {
        return new Message(id, conversationId, seq, senderId, clientMessageId, newText, sentAt, at, false);
    }

    public Message asDeleted() {
        return new Message(id, conversationId, seq, senderId, clientMessageId, null, sentAt, editedAt, true);
    }

    public boolean edited() {
        return editedAt != null;
    }
}
