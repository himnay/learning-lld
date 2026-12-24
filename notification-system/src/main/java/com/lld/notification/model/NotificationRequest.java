package com.lld.notification.model;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * What a caller (order service, auth service, campaign tool) asks for. The idempotency key makes
 * retries safe: the same key never produces a second notification.
 */
public record NotificationRequest(
        String idempotencyKey,
        List<String> userIds,
        Category category,
        Priority priority,
        String templateId,
        Map<String, String> variables,
        Set<Channel> channels,
        Instant sendAt) {

    public NotificationRequest {
        Objects.requireNonNull(idempotencyKey, "idempotencyKey");
        Objects.requireNonNull(category, "category");
        Objects.requireNonNull(priority, "priority");
        Objects.requireNonNull(templateId, "templateId");
        userIds = List.copyOf(new LinkedHashSet<>(userIds)); // merged lists often name someone twice
        variables = Map.copyOf(variables);
        channels = Set.copyOf(channels);
        if (userIds.isEmpty()) {
            throw new IllegalArgumentException("At least one recipient is required");
        }
        if (channels.isEmpty()) {
            throw new IllegalArgumentException("At least one channel is required");
        }
    }

    public static Builder builder(String idempotencyKey, Category category, String templateId) {
        return new Builder(idempotencyKey, category, templateId);
    }

    public static final class Builder {
        private final String idempotencyKey;
        private final Category category;
        private final String templateId;
        private final List<String> userIds = new ArrayList<>();
        private final Map<String, String> variables = new HashMap<>();
        private final Set<Channel> channels = EnumSet.noneOf(Channel.class);
        private Priority priority = Priority.NORMAL;
        private Instant sendAt;

        private Builder(String idempotencyKey, Category category, String templateId) {
            this.idempotencyKey = idempotencyKey;
            this.category = category;
            this.templateId = templateId;
        }

        public Builder to(String... userIds) {
            return to(List.of(userIds));
        }

        public Builder to(Collection<String> userIds) {
            this.userIds.addAll(userIds);
            return this;
        }

        public Builder via(Channel... channels) {
            this.channels.addAll(List.of(channels));
            return this;
        }

        public Builder var(String name, String value) {
            variables.put(name, value);
            return this;
        }

        public Builder priority(Priority priority) {
            this.priority = priority;
            return this;
        }

        public Builder sendAt(Instant sendAt) {
            this.sendAt = sendAt;
            return this;
        }

        public NotificationRequest build() {
            return new NotificationRequest(idempotencyKey, userIds, category, priority, templateId, variables,
                    channels, sendAt);
        }
    }
}
