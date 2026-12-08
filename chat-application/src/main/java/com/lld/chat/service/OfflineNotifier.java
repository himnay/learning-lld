package com.lld.chat.service;

import com.lld.chat.model.Message;

/** Integration point with the notification system: called for recipients with no connected device. */
@FunctionalInterface
public interface OfflineNotifier {
    void notifyOffline(String userId, Message message);

    static OfflineNotifier none() {
        return (userId, message) -> { };
    }
}
