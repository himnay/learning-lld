package com.lld.ridesharing.pricing;

import com.lld.ridesharing.geo.GeoPoint;
import com.lld.ridesharing.model.Money;
import com.lld.ridesharing.model.RideType;

import java.time.Duration;
import java.time.Instant;
import java.util.Optional;

/**
 * An upfront price for one rider, route and ride type, with the surge it includes. Requesting a ride within its
 * validity charges exactly this price, whatever happens to surge in the meantime.
 */
public record Quote(String id, String riderId, RideType type, GeoPoint pickup, GeoPoint dropoff, double distanceKm,
                    Duration tripTime, double surge, Money fare, Instant expiresAt, Optional<Duration> pickupEta) {

    public boolean isExpired(Instant now) {
        return !now.isBefore(expiresAt);
    }
}
