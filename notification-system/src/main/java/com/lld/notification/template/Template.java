package com.lld.notification.template;

import com.lld.notification.model.Channel;

import java.util.Locale;
import java.util.Objects;

/** {@code {{name}}} placeholders. Each (id, channel) needs at least an English version as the fallback. */
public record Template(String id, Channel channel, Locale locale, String subject, String body) {

    public Template {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(channel, "channel");
        Objects.requireNonNull(locale, "locale");
        Objects.requireNonNull(body, "body");
    }
}
