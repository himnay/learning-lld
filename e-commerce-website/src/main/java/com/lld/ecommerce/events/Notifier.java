package com.lld.ecommerce.events;

/** Sends a message to a customer: email, push, text. */
@FunctionalInterface
public interface Notifier {

    void send(String customerId, String message);
}
