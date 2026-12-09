package com.lld.airline.flight;

import com.lld.airline.model.Cabin;
import com.lld.airline.model.Money;

import java.time.Duration;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** The fare classes of one flight, each cabin's from the highest fare down, with limits that never grow downwards. */
public record FareLadder(List<FareBucket> buckets) {

    public FareLadder {
        buckets = List.copyOf(buckets);
        Set<Character> codes = new HashSet<>();
        for (FareBucket bucket : buckets) {
            if (!codes.add(bucket.code())) {
                throw new IllegalArgumentException("Fare class " + bucket.code() + " appears twice");
            }
        }
        for (Cabin cabin : Cabin.values()) {
            List<FareBucket> ladder = buckets.stream().filter(bucket -> bucket.cabin() == cabin).toList();
            for (int i = 0; i < ladder.size(); i++) {
                FareBucket bucket = ladder.get(i);
                if (i == 0 && bucket.limitPercent() != 100) {
                    throw new IllegalArgumentException("The top fare in " + cabin.label() + " must be able to sell every seat");
                }
                if (i > 0 && (bucket.limitPercent() > ladder.get(i - 1).limitPercent()
                        || bucket.price().compareTo(ladder.get(i - 1).price()) > 0)) {
                    throw new IllegalArgumentException("Fares in a cabin go from the highest to the lowest, with limits that never grow");
                }
            }
        }
    }

    public List<FareBucket> cabin(Cabin cabin) {
        return buckets.stream().filter(bucket -> bucket.cabin() == cabin).toList();
    }

    /**
     * A typical ladder. Business: J (flexible) and C (7-day advance purchase, 60% of the cabin). Economy: Y (flexible,
     * 3x the base fare), M (2x, 70%), K (1.4x, 45%, 7 days ahead) and Q (the base fare, 20%, 14 days ahead).
     */
    public static FareLadder standard(Money economy, Money business) {
        return new FareLadder(List.of(
                new FareBucket('J', Cabin.BUSINESS, business, 100, true, Duration.ZERO),
                new FareBucket('C', Cabin.BUSINESS, business.percent(70), 60, false, Duration.ofDays(7)),
                new FareBucket('Y', Cabin.ECONOMY, economy.percent(300), 100, true, Duration.ZERO),
                new FareBucket('M', Cabin.ECONOMY, economy.percent(200), 70, false, Duration.ZERO),
                new FareBucket('K', Cabin.ECONOMY, economy.percent(140), 45, false, Duration.ofDays(7)),
                new FareBucket('Q', Cabin.ECONOMY, economy, 20, false, Duration.ofDays(14))));
    }
}
