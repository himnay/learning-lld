package com.lld.chat.service;

/** A request the chat rules do not allow (not a member, edit window passed, blocked, ...). */
public class ChatException extends RuntimeException {
    public ChatException(String message) {
        super(message);
    }
}
