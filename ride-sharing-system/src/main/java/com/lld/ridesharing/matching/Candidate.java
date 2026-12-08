package com.lld.ridesharing.matching;

import com.lld.ridesharing.driver.Driver;

import java.time.Duration;

/** A free driver who could take the ride, with the straight-line distance and the time to reach the pickup. */
public record Candidate(Driver driver, double distanceKm, Duration eta) {
}
