package com.lld.airline.search;

import java.time.Duration;

/** How far a search may go: stops, time between flights, and total journey time. */
public record SearchLimits(int maxStops, Duration maxLayover, Duration maxJourney) {

    public SearchLimits {
        if (maxStops < 0 || maxLayover.isNegative() || maxJourney.isNegative()) {
            throw new IllegalArgumentException("Search limits cannot be negative");
        }
    }
}
