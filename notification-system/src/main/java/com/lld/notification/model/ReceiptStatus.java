package com.lld.notification.model;

/** What a provider webhook reports after accepting a message. */
public enum ReceiptStatus {
    DELIVERED,
    /** Hard bounce: the address does not exist. It goes on the suppression list. */
    BOUNCED
}
