package com.lld.hotel.pricing;

/** How a stay is sold: flexible and paid at check-out, or cheaper but prepaid and non-refundable. */
public enum RatePlan {
    FLEXIBLE("Flexible", 0, false, CancellationPolicy.flexible()),
    NON_REFUNDABLE("Non-refundable", 12, true, CancellationPolicy.nonRefundable());

    private final String label;
    private final int percentOff;
    private final boolean prepaid;
    private final CancellationPolicy cancellation;

    RatePlan(String label, int percentOff, boolean prepaid, CancellationPolicy cancellation) {
        this.label = label;
        this.percentOff = percentOff;
        this.prepaid = prepaid;
        this.cancellation = cancellation;
    }

    public String label() {
        return label;
    }

    public int percentOff() {
        return percentOff;
    }

    /** Prepaid plans charge the whole stay at confirmation; the others only guarantee it with a card hold. */
    public boolean prepaid() {
        return prepaid;
    }

    public CancellationPolicy cancellation() {
        return cancellation;
    }
}
