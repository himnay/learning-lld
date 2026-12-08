package com.lld.chat.model;

import java.util.List;

/**
 * One page of history in ascending order. Pass {@code nextBeforeSeq} back to get the previous page; seq
 * cursors stay stable while new messages arrive, unlike offsets.
 */
public record MessagePage(List<Message> messages, Long nextBeforeSeq, boolean hasMore) {
    public MessagePage {
        messages = List.copyOf(messages);
    }
}
