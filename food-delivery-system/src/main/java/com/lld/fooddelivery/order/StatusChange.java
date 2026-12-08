package com.lld.fooddelivery.order;

import java.time.Instant;

/** One entry of an order's audit trail: what changed, when, who did it and why. */
public record StatusChange(OrderStatus status, Instant at, String by, String note) { }
