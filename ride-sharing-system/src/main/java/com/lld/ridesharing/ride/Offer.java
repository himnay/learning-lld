package com.lld.ridesharing.ride;

import java.time.Duration;
import java.time.Instant;

/** An open offer of a ride to one driver; it lapses at {@code expiresAt}. */
public record Offer(String driverId, Instant sentAt, Instant expiresAt, Duration pickupEta) {

    public boolean isExpired(Instant now) {
        return !now.isBefore(expiresAt);
    }
}
