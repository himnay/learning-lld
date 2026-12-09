package com.lld.otp.delivery;

/** A gateway that sends texts or emails: an SMS aggregator, an email service. */
public interface Provider {

    String name();

    Channel channel();

    /** Hands the message to the network, or throws {@link DeliveryException}. */
    void deliver(String to, String text);
}
