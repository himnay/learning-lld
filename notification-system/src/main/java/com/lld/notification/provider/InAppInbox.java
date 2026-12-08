package com.lld.notification.provider;

import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** The bell icon: newest first, bounded per user, idempotent per delivery, with unread counts. */
public final class InAppInbox {

    public record Item(String deliveryId, String subject, String body, Instant receivedAt) {
    }

    private final int capacityPerUser;
    private final Map<String, Deque<Item>> inboxes = new HashMap<>();
    private final Map<String, Set<String>> readIds = new HashMap<>();
    private final Set<String> seenDeliveryIds = new HashSet<>();

    public InAppInbox(int capacityPerUser) {
        if (capacityPerUser < 1) {
            throw new IllegalArgumentException("capacityPerUser must be >= 1");
        }
        this.capacityPerUser = capacityPerUser;
    }

    public synchronized boolean add(String userId, Item item) {
        if (!seenDeliveryIds.add(item.deliveryId())) {
            return false;
        }
        Deque<Item> inbox = inboxes.computeIfAbsent(userId, k -> new ArrayDeque<>());
        inbox.addFirst(item);
        while (inbox.size() > capacityPerUser) {
            Item dropped = inbox.removeLast();
            readIds.getOrDefault(userId, new HashSet<>()).remove(dropped.deliveryId());
        }
        return true;
    }

    public synchronized List<Item> items(String userId) {
        return List.copyOf(inboxes.getOrDefault(userId, new ArrayDeque<>()));
    }

    public synchronized long unreadCount(String userId) {
        Set<String> read = readIds.getOrDefault(userId, Set.of());
        return inboxes.getOrDefault(userId, new ArrayDeque<>()).stream()
                .filter(item -> !read.contains(item.deliveryId()))
                .count();
    }

    public synchronized void markRead(String userId, String deliveryId) {
        readIds.computeIfAbsent(userId, k -> new HashSet<>()).add(deliveryId);
    }

    public synchronized void markAllRead(String userId) {
        inboxes.getOrDefault(userId, new ArrayDeque<>()).forEach(item -> markRead(userId, item.deliveryId()));
    }
}
