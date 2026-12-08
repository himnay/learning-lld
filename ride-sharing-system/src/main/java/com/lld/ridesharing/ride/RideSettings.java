package com.lld.ridesharing.ride;

import java.time.Duration;
import java.util.List;

/**
 * Rules of the service.
 *
 * @param quoteValidity       how long an upfront price can be accepted
 * @param offerTimeout        how long a driver has to answer an offer
 * @param matchingTimeout     how long a ride looks for a driver before giving up
 * @param searchRadiiKm       search radii, tried in order while nobody closer is free
 * @param staleAfter          a driver not heard from for this long gets no offers and is taken offline
 * @param driverLostAfter     a driver on the way to a pickup not heard from for this long is replaced
 * @param maxClockSkew        pings stamped further than this into the future are ignored
 * @param freeCancellation    a rider may cancel free for this long after a driver accepts
 * @param driverLateGrace     cancelling is free once the driver is this much later than the promised pickup
 * @param freeWaiting         free waiting time at the pickup, after which waiting is charged per minute
 * @param noShowWait          how long a driver must wait before reporting a no-show
 * @param arrivalRadiusKm     a driver can mark arrival only this close to the pickup
 * @param sameDropOffKm       a trip ending further than this from the quoted drop-off is priced again
 * @param maxSpeedKmh         a GPS jump faster than this is not added to the trip distance
 * @param driverSharePercent  the driver's share of the fare after the booking fee
 */
public record RideSettings(Duration quoteValidity, Duration offerTimeout, Duration matchingTimeout,
                           List<Double> searchRadiiKm, Duration staleAfter, Duration driverLostAfter,
                           Duration maxClockSkew,
                           Duration freeCancellation, Duration driverLateGrace, Duration freeWaiting,
                           Duration noShowWait, double arrivalRadiusKm, double sameDropOffKm, double maxSpeedKmh,
                           int driverSharePercent) {

    public static RideSettings defaults() {
        return new RideSettings(Duration.ofMinutes(5), Duration.ofSeconds(15), Duration.ofMinutes(3),
                List.of(3.0, 6.0), Duration.ofSeconds(30), Duration.ofMinutes(2), Duration.ofSeconds(10), Duration.ofMinutes(2),
                Duration.ofMinutes(5), Duration.ofMinutes(2), Duration.ofMinutes(5), 0.25, 0.5, 150, 75);
    }
}
