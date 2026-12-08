package com.lld.fooddelivery.dispatch;

import java.time.Instant;
import java.util.List;

/** Orders candidate partners for a request, best first. Strategy pattern: swap without touching dispatch. */
public interface AssignmentStrategy {

    List<Candidate> rank(DispatchRequest request, List<Candidate> candidates, Instant now);
}
