package com.lld.ecommerce.events;

import java.time.Clock;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ConcurrentSkipListMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * The transactional outbox. A service appends an event in the same critical section (in a database: the same
 * transaction) as the change it describes, so the change and the event exist together or not at all, and the relay
 * publishes it later. Writing the change and then calling the message bus directly would lose the event if the
 * process died in between, or publish an event for a change that was rolled back.
 * <p>
 * Callers append while holding the aggregate's lock, so the events of one aggregate get increasing ids in version
 * order; events of different aggregates may interleave in any order.
 */
public final class Outbox {

    private final Clock clock;
    private final AtomicLong ids = new AtomicLong();
    private final ConcurrentSkipListMap<Long, OutboxEvent> pending = new ConcurrentSkipListMap<>();
    private final List<OutboxEvent> published = Collections.synchronizedList(new ArrayList<>());

    public Outbox(Clock clock) {
        this.clock = clock;
    }

    public OutboxEvent append(String aggregateId, long version, DomainEvent payload) {
        long id = ids.incrementAndGet();
        OutboxEvent event = new OutboxEvent(id, aggregateId, version, payload, clock.instant());
        pending.put(id, event);
        return event;
    }

    /** Unpublished events, oldest first. */
    public List<OutboxEvent> pending() {
        return List.copyOf(pending.values());
    }

    void markPublished(long id) {
        OutboxEvent event = pending.remove(id);
        if (event != null) {
            published.add(event);
        }
    }

    /** Published events, kept here for inspection; production deletes them after a while. */
    public List<OutboxEvent> published() {
        synchronized (published) {
            return List.copyOf(published);
        }
    }
}
