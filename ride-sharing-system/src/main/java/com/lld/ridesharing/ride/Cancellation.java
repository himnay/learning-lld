package com.lld.ridesharing.ride;

import com.lld.ridesharing.model.Money;

/** How a ride was cancelled and what the rider paid for it. */
public record Cancellation(String rideId, String reason, Money fee) {
}
