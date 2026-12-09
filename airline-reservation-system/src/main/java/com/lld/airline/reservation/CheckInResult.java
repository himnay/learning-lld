package com.lld.airline.reservation;

import java.util.List;

/** Boarding passes once the whole party has seats; otherwise the names still waiting for seats at the gate. */
public record CheckInResult(String locator, String flightId, List<BoardingPass> boardingPasses,
                            List<String> waitingForSeats) {
}
