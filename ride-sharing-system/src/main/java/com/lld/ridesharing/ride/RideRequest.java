package com.lld.ridesharing.ride;

/** A rider accepting a quote. The app sends the same idempotency key again when it retries after a timeout. */
public record RideRequest(String idempotencyKey, String riderId, String quoteId) {
}
