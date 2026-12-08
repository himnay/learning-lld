package com.lld.notification.model;

public enum DeliveryStatus {
    /** Waiting in the queue (possibly scheduled for later). */
    QUEUED,
    /** Claimed by a worker. */
    SENDING,
    /** Accepted by the provider; a receipt may still turn it into DELIVERED or FAILED. */
    SENT,
    DELIVERED,
    FAILED,
    /** Retries exhausted; waits in the dead-letter queue for a redrive. */
    DEAD_LETTERED,
    /** Not sent on purpose: opted out, no address, rate limited, suppression list. */
    SUPPRESSED,
    CANCELLED
}
