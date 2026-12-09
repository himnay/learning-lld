package com.lld.bookstore;

/** Sends a customer a message (email, push). Implementations must be thread-safe and must not call back into the store. */
public interface Notifier {

    void notify(String customerId, String message);
}
