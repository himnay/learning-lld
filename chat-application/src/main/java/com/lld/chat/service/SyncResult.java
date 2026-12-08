package com.lld.chat.service;

import com.lld.chat.event.ConversationEvent;

import java.util.List;
import java.util.Map;

/** Events a device has not acknowledged yet, per conversation, in seq order. Sync again while {@code hasMore}. */
public record SyncResult(Map<String, List<ConversationEvent>> events, boolean hasMore) {
    public SyncResult {
        events = Map.copyOf(events);
    }
}
