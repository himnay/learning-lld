package com.lld.movieticket.pricing;

import java.math.BigDecimal;
import java.time.Instant;

/** How much of a confirmed booking is refunded when the user cancels. */
@FunctionalInterface
public interface RefundPolicy {

    BigDecimal refundFor(BigDecimal paid, Instant cancelledAt, Instant showStart);
}
