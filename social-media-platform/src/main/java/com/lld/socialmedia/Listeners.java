package com.lld.socialmedia;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * Listeners of one kind, called in the order they were added, after the change they hear about has committed. Each
 * call is isolated: a listener that throws becomes a dead letter and the others still run, so a failing consumer
 * (notifications, say) neither turns a committed write into an error nor starves the feed. In production the same
 * guarantee comes from a transactional outbox and a log such as Kafka, where each consumer retries from its own offset.
 */
public final class Listeners<L> {

    private final List<L> listeners = new CopyOnWriteArrayList<>();
    private final List<String> deadLetters = new CopyOnWriteArrayList<>();

    public void add(L listener) {
        listeners.add(listener);
    }

    /** Calls every listener; {@code event} describes the change and is only built if a listener fails. */
    public void emit(Supplier<String> event, Consumer<L> call) {
        for (L listener : listeners) {
            try {
                call.accept(listener);
            } catch (RuntimeException failure) {
                deadLetters.add(event.get() + ": " + failure.getMessage());
            }
        }
    }

    /** Events some listener failed on, kept so they can be replayed. */
    public List<String> deadLetters() {
        return List.copyOf(deadLetters);
    }
}
