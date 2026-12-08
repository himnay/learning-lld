package com.lld.movieticket.pricing;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.Instant;

/** 100% if cancelled 24h+ before the show, 50% if 2h+ before, otherwise nothing. */
public final class TieredRefundPolicy implements RefundPolicy {

    @Override
    public BigDecimal refundFor(BigDecimal paid, Instant cancelledAt, Instant showStart) {
        Duration lead = Duration.between(cancelledAt, showStart);
        BigDecimal share;
        if (lead.compareTo(Duration.ofHours(24)) >= 0) {
            share = BigDecimal.ONE;
        } else if (lead.compareTo(Duration.ofHours(2)) >= 0) {
            share = new BigDecimal("0.50");
        } else {
            share = BigDecimal.ZERO;
        }
        return paid.multiply(share).setScale(2, RoundingMode.HALF_UP);
    }
}
