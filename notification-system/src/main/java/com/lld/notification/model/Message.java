package com.lld.notification.model;

import java.util.Objects;

/** Rendered content. {@code subject} is null for channels without one (SMS). */
public record Message(String subject, String body) {

    public Message {
        Objects.requireNonNull(body, "body");
    }
}
