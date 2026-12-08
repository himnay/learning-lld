package com.lld.fooddelivery.dispatch;

import java.time.Duration;

/** An available partner near a pickup, with what a strategy needs to rank them. */
public record Candidate(DeliveryPartner partner, double distanceKm, Duration toPickup, Duration idle) { }
