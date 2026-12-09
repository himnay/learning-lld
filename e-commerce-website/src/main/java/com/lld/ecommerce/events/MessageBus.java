package com.lld.ecommerce.events;

/** Where the relay publishes events. Throws if it could not take the event; the relay then tries again later. */
public interface MessageBus {

    void publish(OutboxEvent event);
}
