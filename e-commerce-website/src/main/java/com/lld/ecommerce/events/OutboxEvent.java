package com.lld.ecommerce.events;

import java.time.Instant;

/**
 * An event as stored in the outbox: a global id (the publishing order), the aggregate it belongs to, and its
 * version within that aggregate (1, 2, 3, ...), which consumers use to drop duplicates and spot gaps.
 */
public record OutboxEvent(long id, String aggregateId, long version, DomainEvent payload, Instant at) {

    public String type() {
        return payload.getClass().getSimpleName();
    }

    @Override
    public String toString() {
        return "#" + id + " " + type() + " " + aggregateId + " v" + version;
    }
}
