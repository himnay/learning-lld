package com.lld.ecommerce.events;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Delivers each event to every subscriber, in turn. If one throws, the publish fails and the relay sends the event
 * again later, to all of them: so delivery is at least once, and each subscriber sits behind an {@link Inbox}.
 * (With Kafka each consumer group would keep its own offset instead.)
 */
public final class InMemoryBus implements MessageBus {

    private final List<EventHandler> subscribers = new CopyOnWriteArrayList<>();

    public void subscribe(EventHandler subscriber) {
        subscribers.add(subscriber);
    }

    @Override
    public void publish(OutboxEvent event) {
        for (EventHandler subscriber : subscribers) {
            subscriber.handle(event);
        }
    }
}
