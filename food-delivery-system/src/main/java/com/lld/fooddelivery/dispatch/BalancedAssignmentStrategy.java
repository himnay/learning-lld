package com.lld.fooddelivery.dispatch;

import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;

/**
 * Minimises wasted minutes: food waiting for the partner (it goes cold, so it counts double) or the partner
 * waiting at the counter. Partners who have been idle longer get a small bonus, so work is shared fairly.
 * Lower score is better.
 */
public final class BalancedAssignmentStrategy implements AssignmentStrategy {

    private final double idleWeight;

    public BalancedAssignmentStrategy(double idleWeight) {
        this.idleWeight = idleWeight;
    }

    @Override
    public List<Candidate> rank(DispatchRequest request, List<Candidate> candidates, Instant now) {
        return candidates.stream()
                .sorted(Comparator.comparingDouble((Candidate c) -> score(request, c, now))
                        .thenComparingDouble(Candidate::distanceKm)
                        .thenComparing(c -> c.partner().id()))
                .toList();
    }

    double score(DispatchRequest request, Candidate candidate, Instant now) {
        double arrives = minutes(candidate.toPickup());
        double ready = Math.max(0, minutes(Duration.between(now, request.readyAt())));
        double foodWaits = Math.max(0, arrives - ready);
        double partnerWaits = Math.max(0, ready - arrives);
        return 2 * foodWaits + partnerWaits - idleWeight * minutes(candidate.idle());
    }

    private static double minutes(Duration duration) {
        return duration.toMillis() / 60_000.0;
    }
}
