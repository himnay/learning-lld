package com.lld.ridesharing.matching;

import java.util.Comparator;
import java.util.List;

/** Orders candidates for a ride; offers go to them in this order, one at a time. */
@FunctionalInterface
public interface DriverRanker {

    List<Candidate> rank(List<Candidate> candidates);

    /** Shortest time to the pickup; then the better-rated driver; then the driver id, so the order is stable. */
    static DriverRanker quickestPickup() {
        Comparator<Candidate> order = Comparator.comparing(Candidate::eta)
                .thenComparing(Comparator.comparingDouble((Candidate c) -> c.driver().rating().average()).reversed())
                .thenComparing(c -> c.driver().id());
        return candidates -> candidates.stream().sorted(order).toList();
    }
}
