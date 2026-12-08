package com.lld.chat.event;

import java.time.Instant;

/**
 * An entry in a conversation's append-only log. {@code seq} is gap-free per conversation, so a device
 * that sees seq 7 after seq 5 knows it missed exactly one event and can fetch it.
 */
public sealed interface ConversationEvent extends ServerEvent
        permits MessagePosted, MessageEdited, MessageDeleted, MemberJoined, MemberLeft {

    long seq();

    Instant at();
}
