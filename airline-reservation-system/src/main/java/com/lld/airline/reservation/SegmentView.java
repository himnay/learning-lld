package com.lld.airline.reservation;

import com.lld.airline.model.Cabin;

import java.time.Instant;
import java.util.Map;

/** A snapshot of one flight of a booking; {@code seats} maps passenger ids to seat codes. */
public record SegmentView(String flightId, String origin, String destination, Instant departure, Instant arrival,
                          Cabin cabin, char fareClass, boolean active, CouponStatus status, Map<String, String> seats) {
}
