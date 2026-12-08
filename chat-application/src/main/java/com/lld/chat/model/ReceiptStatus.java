package com.lld.chat.model;

/** Per-recipient status of one message, the classic one tick / two ticks / blue ticks. */
public enum ReceiptStatus {
    SENT,
    DELIVERED,
    READ
}
