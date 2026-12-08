package com.lld.fooddelivery.dispatch;

import java.time.Instant;

/** An order offered to one partner, who must accept before {@code expiresAt}. */
public record Offer(String orderId, String partnerId, Instant offeredAt, Instant expiresAt) { }
