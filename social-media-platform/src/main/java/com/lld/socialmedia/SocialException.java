package com.lld.socialmedia;

/** A request the platform refuses, with a message meant for people. */
public class SocialException extends RuntimeException {

    public SocialException(String message) {
        super(message);
    }
}
