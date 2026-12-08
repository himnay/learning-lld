package com.lld.fooddelivery.dispatch;

import java.time.Instant;
import java.util.Comparator;
import java.util.List;

/** Closest partner first. Simple and fast pickups, but ignores food readiness and fairness. */
public final class NearestPartnerStrategy implements AssignmentStrategy {

    @Override
    public List<Candidate> rank(DispatchRequest request, List<Candidate> candidates, Instant now) {
        return candidates.stream()
                .sorted(Comparator.comparingDouble(Candidate::distanceKm).thenComparing(c -> c.partner().id()))
                .toList();
    }
}
