package com.lld.ridesharing.pricing;

import com.lld.ridesharing.model.Money;

import java.time.Duration;

/** Prices for one ride type. */
public record FareCard(Money base, Money perKm, Money perMinute, Money minimum, Money bookingFee,
                       Money cancellationFee) {

    public static FareCard of(String base, String perKm, String perMinute, String minimum, String bookingFee,
                              String cancellationFee) {
        return new FareCard(Money.of(base), Money.of(perKm), Money.of(perMinute), Money.of(minimum),
                Money.of(bookingFee), Money.of(cancellationFee));
    }

    /** (base + distance + time) x surge, at least the minimum, plus the booking fee, which is never surged. */
    public Money price(double km, Duration time, double surge) {
        Money trip = base.plus(perKm.times(km)).plus(perMinute.times(time.toSeconds() / 60.0));
        return Money.max(minimum, trip.times(surge)).plus(bookingFee);
    }

    /** Every whole minute the driver waited beyond the free minutes, at the per-minute rate. */
    public Money waiting(Duration waited, Duration free) {
        long minutes = waited.minus(free).toMinutes();
        return minutes > 0 ? perMinute.times(minutes) : Money.ZERO;
    }
}
