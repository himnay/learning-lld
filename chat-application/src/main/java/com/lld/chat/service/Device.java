package com.lld.chat.service;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;

final class Device {

    final String id;
    final String userId;
    final String name;
    /** Highest acknowledged seq per conversation. */
    final Map<String, Long> cursors = new ConcurrentHashMap<>();
    /** Null while disconnected; compare-and-set so a broken old socket cannot clear a fresh connection. */
    final AtomicReference<EventSink> sink = new AtomicReference<>();

    Device(String id, String userId, String name) {
        this.id = id;
        this.userId = userId;
        this.name = name;
    }
}
