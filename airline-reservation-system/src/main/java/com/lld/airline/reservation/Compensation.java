package com.lld.airline.reservation;

import com.lld.airline.model.Money;

import java.time.Duration;

/**
 * Compensation for being denied boarding against one's will, in the style of EU Regulation 261/2004: by the distance
 * of the journey, halved if the new flight arrives soon enough after the original.
 */
public final class Compensation {

    private Compensation() {
    }

    /**
     * @param distanceKm great-circle distance from where the passenger was denied to the end of the journey
     * @param delay      how much later the new flight arrives, or null if the passenger could not be rebooked
     */
    public static Money deniedBoarding(double distanceKm, Duration delay) {
        Money full;
        Duration halfWithin;
        if (distanceKm <= 1500) {
            full = Money.of("250.00");
            halfWithin = Duration.ofHours(2);
        } else if (distanceKm <= 3500) {
            full = Money.of("400.00");
            halfWithin = Duration.ofHours(3);
        } else {
            full = Money.of("600.00");
            halfWithin = Duration.ofHours(4);
        }
        return delay != null && delay.compareTo(halfWithin) <= 0 ? full.percent(50) : full;
    }
}
