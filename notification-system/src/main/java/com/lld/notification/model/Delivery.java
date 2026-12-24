package com.lld.notification.model;

import java.time.Instant;
import java.util.Objects;

/**
 * One message to one address on one channel: the unit that is queued, retried and tracked.
 *
 * <p>All state changes are synchronized on the delivery and guarded by a <b>fencing token</b>. A
 * worker receives a token when it claims the delivery; if the claim is taken back (the worker looked
 * dead and the visibility timeout expired), the old token stops working and the slow worker's late
 * result is ignored instead of overwriting the newer one.
 */
public final class Delivery {

    private final String id;
    private final long sequence;
    private final String notificationId;
    private final String userId;
    private final Channel channel;
    private final Category category;
    private final Priority priority;
    private final String address;
    private final Message message;

    private DeliveryStatus status;
    private int claimToken;
    private int attempts;
    private boolean passedRateLimit;
    private Instant readyAt;
    private Instant claimedAt;
    private String lastError;
    private String provider;
    private String providerMessageId;

    private Delivery(String id, long sequence, String notificationId, String userId, Channel channel,
                     Category category, Priority priority, String address, Message message, Instant readyAt,
                     DeliveryStatus status, String lastError) {
        this.id = Objects.requireNonNull(id, "id");
        this.sequence = sequence;
        this.notificationId = Objects.requireNonNull(notificationId, "notificationId");
        this.userId = Objects.requireNonNull(userId, "userId");
        this.channel = Objects.requireNonNull(channel, "channel");
        this.category = Objects.requireNonNull(category, "category");
        this.priority = Objects.requireNonNull(priority, "priority");
        this.address = address;
        this.message = message;
        this.readyAt = readyAt;
        this.status = status;
        this.lastError = lastError;
    }

    public static Delivery queued(String id, long sequence, String notificationId, String userId, Channel channel,
                                  Category category, Priority priority, String address, Message message,
                                  Instant readyAt) {
        return new Delivery(id, sequence, notificationId, userId, channel, category, priority,
                Objects.requireNonNull(address, "address"), Objects.requireNonNull(message, "message"),
                Objects.requireNonNull(readyAt, "readyAt"), DeliveryStatus.QUEUED, null);
    }

    public static Delivery suppressed(String id, long sequence, String notificationId, String userId, Channel channel,
                                      Category category, Priority priority, String address, String reason) {
        return new Delivery(id, sequence, notificationId, userId, channel, category, priority, address, null, null,
                DeliveryStatus.SUPPRESSED, reason);
    }

    /** A worker takes the delivery. Returns its fencing token, or -1 if it is no longer QUEUED (e.g. cancelled). */
    public synchronized int claim(Instant now) {
        if (status != DeliveryStatus.QUEUED) {
            return -1;
        }
        status = DeliveryStatus.SENDING;
        claimedAt = now;
        return ++claimToken;
    }

    public synchronized int recordAttempt() {
        return ++attempts;
    }

    public synchronized void passRateLimit() {
        passedRateLimit = true;
    }

    public synchronized boolean passedRateLimit() {
        return passedRateLimit;
    }

    /** Back to the queue (retry, quiet hours, rate limit). False if this worker no longer owns the claim. */
    public synchronized boolean requeue(int token, Instant readyAt, String reason) {
        if (!owns(token)) {
            return false;
        }
        this.status = DeliveryStatus.QUEUED;
        this.readyAt = readyAt;
        this.claimedAt = null;
        this.lastError = reason;
        return true;
    }

    public synchronized boolean markSent(int token, String provider, String providerMessageId) {
        if (!owns(token)) {
            return false;
        }
        this.status = DeliveryStatus.SENT;
        this.provider = provider;
        this.providerMessageId = providerMessageId;
        this.lastError = null;
        return true;
    }

    public synchronized boolean finish(int token, DeliveryStatus outcome, String reason) {
        if (!owns(token)) {
            return false;
        }
        this.status = outcome;
        this.lastError = reason;
        return true;
    }

    public synchronized boolean cancel() {
        if (status != DeliveryStatus.QUEUED) {
            return false;
        }
        status = DeliveryStatus.CANCELLED;
        return true;
    }

    /** Visibility timeout: takes back a claim older than {@code cutoff}; the old worker's token stops working. */
    public synchronized boolean reclaimIfStuck(Instant cutoff, Instant now) {
        if (status != DeliveryStatus.SENDING || claimedAt == null || !claimedAt.isBefore(cutoff)) {
            return false;
        }
        claimToken++;
        status = DeliveryStatus.QUEUED;
        readyAt = now;
        claimedAt = null;
        return true;
    }

    /** From the dead-letter queue back into the queue with a fresh retry budget. */
    public synchronized boolean redrive(Instant now) {
        if (status != DeliveryStatus.DEAD_LETTERED) {
            return false;
        }
        status = DeliveryStatus.QUEUED;
        attempts = 0;
        readyAt = now;
        lastError = null;
        return true;
    }

    /** Provider webhook. Only a SENT delivery changes, so duplicate and late receipts are ignored. */
    public synchronized boolean applyReceipt(boolean delivered, String reason) {
        if (status != DeliveryStatus.SENT) {
            return false;
        }
        status = delivered ? DeliveryStatus.DELIVERED : DeliveryStatus.FAILED;
        lastError = delivered ? null : reason;
        return true;
    }

    private boolean owns(int token) {
        return status == DeliveryStatus.SENDING && claimToken == token;
    }

    public String id() {
        return id;
    }

    public long sequence() {
        return sequence;
    }

    public String notificationId() {
        return notificationId;
    }

    public String userId() {
        return userId;
    }

    public Channel channel() {
        return channel;
    }

    public Category category() {
        return category;
    }

    public Priority priority() {
        return priority;
    }

    public String address() {
        return address;
    }

    public Message message() {
        return message;
    }

    public synchronized DeliveryStatus status() {
        return status;
    }

    public synchronized int attempts() {
        return attempts;
    }

    public synchronized Instant readyAt() {
        return readyAt;
    }

    public synchronized String lastError() {
        return lastError;
    }

    public synchronized String provider() {
        return provider;
    }

    public synchronized String providerMessageId() {
        return providerMessageId;
    }

    @Override
    public synchronized String toString() {
        return id + "[" + channel + " -> " + address + ", " + status
                + (provider == null ? "" : " via " + provider)
                + (lastError == null ? "" : ", " + lastError) + "]";
    }
}
