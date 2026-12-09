package com.lld.airline.reservation;

/** A boarding pass: lap infants show "INF" as their seat. Lower groups board first. */
public record BoardingPass(String locator, String passengerId, String name, String flightId, String seat, int group,
                           int sequence) {
}
