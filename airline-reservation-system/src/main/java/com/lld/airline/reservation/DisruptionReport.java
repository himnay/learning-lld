package com.lld.airline.reservation;

import java.util.List;

/** Bookings moved to other flights, refunded because nothing could take them, and waitlist requests ended. */
public record DisruptionReport(String flightId, List<String> rebooked, List<String> refunded, List<String> waitlistEnded) {
}
