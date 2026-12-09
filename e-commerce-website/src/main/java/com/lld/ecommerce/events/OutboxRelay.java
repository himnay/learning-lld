package com.lld.ecommerce.events;

import java.util.HashSet;
import java.util.Set;
import java.util.function.Consumer;

/**
 * Moves events from the outbox to the bus, oldest first, and marks each published only after the bus took it. If the
 * relay dies between the two, the event is sent again: delivery is at least once, never at most once. One relay runs
 * at a time (in production: one per outbox partition, chosen by a lease).
 */
public final class OutboxRelay {

    private final Outbox outbox;
    private final MessageBus bus;
    private final Consumer<OutboxEvent> afterPublish;

    /** {@code afterPublish} runs between publishing and marking: a seam where tests make the relay crash. */
    public OutboxRelay(Outbox outbox, MessageBus bus, Consumer<OutboxEvent> afterPublish) {
        this.outbox = outbox;
        this.bus = bus;
        this.afterPublish = afterPublish;
    }

    /**
     * Publishes what is pending. When an event fails, the later events of the same aggregate wait for the next run,
     * so they can never overtake it (a refund must not arrive before its capture); other aggregates carry on.
     * Returns how many events were published.
     */
    public synchronized int publishPending() {
        Set<String> heldBack = new HashSet<>();
        int published = 0;
        for (OutboxEvent event : outbox.pending()) {
            if (heldBack.contains(event.aggregateId())) {
                continue;
            }
            try {
                bus.publish(event);
            } catch (RuntimeException notTaken) {
                heldBack.add(event.aggregateId());
                continue;
            }
            afterPublish.accept(event);
            outbox.markPublished(event.id());
            published++;
        }
        return published;
    }
}
