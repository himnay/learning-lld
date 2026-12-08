package com.lld.chat.model;

import java.time.Duration;
import java.util.Objects;

public record ChatSettings(Duration editWindow, Duration deleteWindow, int maxGroupSize, int maxMessageLength,
                           Duration typingThrottle) {

    public ChatSettings {
        Objects.requireNonNull(editWindow, "editWindow");
        Objects.requireNonNull(deleteWindow, "deleteWindow");
        Objects.requireNonNull(typingThrottle, "typingThrottle");
        if (maxGroupSize < 2 || maxMessageLength < 1) {
            throw new IllegalArgumentException("maxGroupSize must be >= 2 and maxMessageLength >= 1");
        }
    }

    public static ChatSettings defaults() {
        return new ChatSettings(Duration.ofMinutes(15), Duration.ofHours(48), 256, 4096, Duration.ofSeconds(3));
    }

    public ChatSettings withMaxGroupSize(int size) {
        return new ChatSettings(editWindow, deleteWindow, size, maxMessageLength, typingThrottle);
    }
}
