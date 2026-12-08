package com.lld.notification.model;

public enum Channel {
    EMAIL(false),
    SMS(true),
    PUSH(true),
    IN_APP(false);

    private final boolean interruptive;

    Channel(boolean interruptive) {
        this.interruptive = interruptive;
    }

    /** Buzzes the phone, so it respects quiet hours. Email and the in-app inbox wait silently anyway. */
    public boolean interruptive() {
        return interruptive;
    }
}
