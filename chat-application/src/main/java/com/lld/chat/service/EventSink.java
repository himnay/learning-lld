package com.lld.chat.service;

import com.lld.chat.event.ServerEvent;

/**
 * A connected device. In production this is a WebSocket with an outbound queue; implementations must not
 * block for long. The service calls it without holding any conversation lock.
 */
@FunctionalInterface
public interface EventSink {
    void push(ServerEvent event);
}
