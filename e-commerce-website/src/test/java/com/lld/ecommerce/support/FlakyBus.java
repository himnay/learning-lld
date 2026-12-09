package com.lld.ecommerce.support;

import com.lld.ecommerce.events.MessageBus;
import com.lld.ecommerce.events.OutboxEvent;

import java.util.concurrent.atomic.AtomicInteger;

/** A message bus that refuses the next few events when told to, as if it were down. */
public final class FlakyBus implements MessageBus {

    private final MessageBus inner;
    private final AtomicInteger failures = new AtomicInteger();

    public FlakyBus(MessageBus inner) {
        this.inner = inner;
    }

    @Override
    public void publish(OutboxEvent event) {
        if (failures.getAndUpdate(n -> n > 0 ? n - 1 : 0) > 0) {
            throw new IllegalStateException("The message bus is unavailable");
        }
        inner.publish(event);
    }

    public void failNext(int count) {
        failures.set(count);
    }

    public void heal() {
        failures.set(0);
    }
}
