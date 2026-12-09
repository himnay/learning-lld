package com.lld.airline.reservation;

import com.lld.airline.flight.Pricing;
import com.lld.airline.model.Money;
import com.lld.airline.search.SearchLimits;

import java.time.Duration;
import java.util.stream.Stream;

/**
 * The airline's rules: how long holds last, when sales and check-in close, the free-cancellation window, search
 * limits, pricing, and the voucher offered to volunteers.
 *
 * @param holdTime             how long an unpaid booking keeps its seats
 * @param waitlistHoldTime     how long a booking that cleared the waitlist has to pay
 * @param salesCutoff          sales stop this long before departure
 * @param checkInOpens         check-in opens this long before departure
 * @param checkInCloses        check-in, seat changes and rebooking stop this long before departure
 * @param rebookingWindow      how far after the original departure a disrupted passenger may be moved
 * @param freeCancellation     a full refund for this long after booking ...
 * @param freeCancellationLead ... if the trip starts at least this long after booking
 */
public record AirlineSettings(Duration holdTime, Duration waitlistHoldTime, Duration salesCutoff, Duration checkInOpens,
                              Duration checkInCloses, Duration rebookingWindow, Duration freeCancellation,
                              Duration freeCancellationLead, SearchLimits limits, Pricing pricing,
                              Money volunteerVoucher) {

    public AirlineSettings {
        if (Stream.of(holdTime, waitlistHoldTime, salesCutoff, checkInOpens, checkInCloses, rebookingWindow,
                freeCancellation, freeCancellationLead).anyMatch(Duration::isNegative)) {
            throw new IllegalArgumentException("Durations cannot be negative");
        }
        if (checkInCloses.compareTo(checkInOpens) >= 0) {
            throw new IllegalArgumentException("Check-in must open before it closes");
        }
    }

    public static AirlineSettings defaults() {
        return new AirlineSettings(Duration.ofMinutes(20), Duration.ofHours(24), Duration.ofHours(1), Duration.ofHours(24),
                Duration.ofMinutes(45), Duration.ofHours(48), Duration.ofHours(24), Duration.ofDays(7),
                new SearchLimits(2, Duration.ofHours(6), Duration.ofHours(36)), new Pricing(Money.of("25.00"), 75, 10),
                Money.of("300.00"));
    }
}
