package com.lld.airline.reservation;

/**
 * Tells travellers what happened to their booking. Called while locks are held, so it must not block: production
 * writes the message to an outbox and sends it later.
 */
@FunctionalInterface
public interface Notifier {

    void send(String locator, String message);

    static Notifier none() {
        return (locator, message) -> { };
    }
}
