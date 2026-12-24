package com.lld.bookstore;

/** Sends a customer a message (email, push). Implementations must be thread-safe and must not call back into the store. */
public interface Notifier {

    void notify(String customerId, String message);

    /** The same notifier, except that a message that cannot be sent is logged: it must not undo an order. */
    static Notifier neverFailing(Notifier notifier) {
        return (customerId, message) -> {
            try {
                notifier.notify(customerId, message);
            } catch (RuntimeException failure) {
                System.getLogger(Notifier.class.getName())
                        .log(System.Logger.Level.WARNING, "Message to " + customerId + " not sent: " + failure);
            }
        };
    }
}
