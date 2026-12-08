package com.lld.fooddelivery.pricing;

/**
 * Surge from local demand and supply: orders still waiting for a partner near the restaurant compared with
 * available partners there. Stepped (not continuous) so prices do not flicker, and capped.
 */
public record SurgePolicy(int maxPercent) {

    public static SurgePolicy standard() {
        return new SurgePolicy(200);
    }

    public int percentFor(int waitingOrders, int availablePartners) {
        if (waitingOrders == 0) {
            return 100;
        }
        double pressure = (double) waitingOrders / Math.max(1, availablePartners);
        int percent = pressure <= 0.5 ? 100 : pressure <= 1 ? 125 : pressure <= 2 ? 150 : 200;
        return Math.min(percent, maxPercent);
    }
}
