package com.lld.ridesharing.ride;

import com.lld.ridesharing.model.Money;
import com.lld.ridesharing.model.RideType;

import java.time.Duration;

/**
 * The bill for a completed ride. {@code total = fare + waitingFee = paid + unpaid}, and
 * {@code total = driverEarnings + platformFee} exactly.
 */
public record Receipt(String rideId, String riderName, String driverName, RideType type, double distanceKm,
                      Duration tripTime, boolean repriced, Money fare, Money waitingFee, Money total, Money paid,
                      Money unpaid, Money driverEarnings, Money platformFee) {

    public String describe() {
        StringBuilder text = new StringBuilder();
        text.append(String.format("%s with %s, %s, %.2f km in %d min%n", rideId, driverName, type.label(),
                distanceKm, (tripTime.toSeconds() + 30) / 60));
        text.append(String.format("  %-28s %8s%n", repriced ? "Fare (new drop-off, metered)" : "Fare (upfront price)",
                fare));
        if (waitingFee.isPositive()) {
            text.append(String.format("  %-28s %8s%n", "Waiting time", waitingFee));
        }
        text.append(String.format("  %-28s %8s%n", "Total", total));
        if (unpaid.isPositive()) {
            text.append(String.format("  %-28s %8s%n", "Unpaid (card declined)", unpaid));
        }
        text.append(String.format("  %-28s %8s | platform %s", "Driver earns", driverEarnings, platformFee));
        return text.toString();
    }
}
