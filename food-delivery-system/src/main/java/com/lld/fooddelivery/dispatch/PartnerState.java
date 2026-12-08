package com.lld.fooddelivery.dispatch;

import java.time.Instant;

/**
 * Immutable partner state, swapped with compare-and-set. {@code freeSince} keeps running while an offer
 * is pending, so a partner who declines does not lose their place in the fairness order.
 */
public record PartnerState(PartnerStatus status, String orderId, Instant freeSince) {

    public static PartnerState offline() {
        return new PartnerState(PartnerStatus.OFFLINE, null, null);
    }

    public static PartnerState availableSince(Instant now) {
        return new PartnerState(PartnerStatus.AVAILABLE, null, now);
    }

    public PartnerState offered(String order) {
        return new PartnerState(PartnerStatus.OFFERED, order, freeSince);
    }

    public PartnerState offerWithdrawn() {
        return new PartnerState(PartnerStatus.AVAILABLE, null, freeSince);
    }

    public PartnerState busyWith(String order) {
        return new PartnerState(PartnerStatus.BUSY, order, null);
    }
}
