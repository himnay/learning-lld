package com.lld.bookstore.support;

import com.lld.bookstore.Notifier;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

/** Keeps every message, per customer, in the order sent. */
public final class RecordingNotifier implements Notifier {

    private final Map<String, List<String>> messages = new ConcurrentHashMap<>();

    @Override
    public void notify(String customerId, String message) {
        messages.computeIfAbsent(customerId, c -> new CopyOnWriteArrayList<>()).add(message);
    }

    public List<String> messages(String customerId) {
        return List.copyOf(messages.getOrDefault(customerId, List.of()));
    }

    public String last(String customerId) {
        List<String> all = messages(customerId);
        return all.isEmpty() ? null : all.getLast();
    }
}
