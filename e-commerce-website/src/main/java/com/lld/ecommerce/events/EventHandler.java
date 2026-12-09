package com.lld.ecommerce.events;

/** A consumer of events. Throws to refuse an event for now; it will be delivered again. */
@FunctionalInterface
public interface EventHandler {

    void handle(OutboxEvent event);
}
