package com.lld.otp.delivery;

/**
 * A text or email to send. {@link #toString()} leaves out the text, which holds the code, so a message written to a
 * log never leaks one.
 */
public record Message(String id, String challengeId, Channel channel, String to, String text) {

    @Override
    public String toString() {
        return "Message[" + id + " for challenge " + challengeId + " by " + channel + "]";
    }
}
