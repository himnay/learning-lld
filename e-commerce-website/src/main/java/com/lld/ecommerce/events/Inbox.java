package com.lld.ecommerce.events;

import java.util.HashMap;
import java.util.Map;

/**
 * Hands each event to its consumer once. The relay delivers at least once, so a copy (version already seen) is
 * dropped; an event that arrives before its predecessor is refused, so the relay sends it again in order. In
 * production the inbox row and the consumer's own change commit in one transaction; a consumer that calls an
 * outside service (a payment provider) also passes an idempotency key, in case it dies before the inbox commits.
 */
public final class Inbox implements EventHandler {

    private final String name;
    private final EventHandler consumer;
    private final Map<String, Long> versions = new HashMap<>(); // guarded by this
    private int duplicates; // guarded by this

    public Inbox(String name, EventHandler consumer) {
        this.name = name;
        this.consumer = consumer;
    }

    @Override
    public synchronized void handle(OutboxEvent event) {
        long last = versions.getOrDefault(event.aggregateId(), 0L);
        if (event.version() <= last) {
            duplicates++;
            return;
        }
        if (event.version() != last + 1) {
            throw new IllegalStateException("The " + name + " consumer got " + event + " before version " + (last + 1));
        }
        consumer.handle(event);
        versions.put(event.aggregateId(), event.version());
    }

    public synchronized int duplicatesIgnored() {
        return duplicates;
    }

    public String name() {
        return name;
    }
}
