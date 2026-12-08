package com.lld.hotel.pricing;

import com.lld.hotel.model.Money;

import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;

/**
 * What cancelling costs, by how much notice the guest gives before arrival (check-in time on the arrival date,
 * in the hotel's time zone). Tiers are checked from the longest notice down and the first one the notice
 * reaches applies, so "at least 48 hours" includes exactly 48 hours. Less notice than every tier, or not
 * turning up at all, costs the no-show penalty.
 */
public record CancellationPolicy(String description, List<Tier> tiers, Penalty noShow) {

    public record Tier(Duration noticeAtLeast, Penalty penalty) { }

    /** A charge worked out from the booked prices. */
    public sealed interface Penalty {

        Money on(Quote quote);
    }

    public record NoCharge() implements Penalty {
        @Override
        public Money on(Quote quote) {
            return Money.ZERO;
        }
    }

    /** The first night with its tax: the night the hotel can no longer resell. */
    public record FirstNight() implements Penalty {
        @Override
        public Money on(Quote quote) {
            return quote.firstNight().total();
        }
    }

    public record PercentOfStay(int percent) implements Penalty {
        @Override
        public Money on(Quote quote) {
            return quote.total().percent(percent);
        }
    }

    public record WholeStay() implements Penalty {
        @Override
        public Money on(Quote quote) {
            return quote.total();
        }
    }

    public CancellationPolicy {
        tiers = tiers.stream().sorted(Comparator.comparing(Tier::noticeAtLeast).reversed()).toList();
    }

    public static CancellationPolicy flexible() {
        return new CancellationPolicy("Free cancellation until 48 hours before arrival, then the first night",
                List.of(new Tier(Duration.ofHours(48), new NoCharge()), new Tier(Duration.ZERO, new FirstNight())),
                new FirstNight());
    }

    public static CancellationPolicy nonRefundable() {
        return new CancellationPolicy("Non-refundable", List.of(), new WholeStay());
    }

    public Money penalty(Instant cancelledAt, Instant arrival, Quote quote) {
        Duration notice = Duration.between(cancelledAt, arrival);
        return tiers.stream()
                .filter(tier -> notice.compareTo(tier.noticeAtLeast()) >= 0)
                .findFirst()
                .map(Tier::penalty)
                .orElse(noShow)
                .on(quote);
    }

    /** The most this policy can ever charge: what a card guarantee has to cover. */
    public Money maxPenalty(Quote quote) {
        return Stream.concat(tiers.stream().map(Tier::penalty), Stream.of(noShow))
                .map(penalty -> penalty.on(quote))
                .max(Money::compareTo)
                .orElse(Money.ZERO);
    }
}
