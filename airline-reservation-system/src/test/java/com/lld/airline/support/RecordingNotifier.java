package com.lld.airline.support;

import com.lld.airline.reservation.Notifier;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Keeps every message so tests can read what each booking was told. */
public final class RecordingNotifier implements Notifier {

    private final List<String> messages = Collections.synchronizedList(new ArrayList<>());

    @Override
    public void send(String locator, String message) {
        messages.add(locator + ": " + message);
    }

    public List<String> about(String locator) {
        synchronized (messages) {
            return messages.stream()
                    .filter(message -> message.startsWith(locator + ": "))
                    .map(message -> message.substring(locator.length() + 2))
                    .toList();
        }
    }
}
