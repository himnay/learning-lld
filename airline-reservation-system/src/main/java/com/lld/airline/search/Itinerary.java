package com.lld.airline.search;

import com.lld.airline.model.Cabin;
import com.lld.airline.model.Money;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZonedDateTime;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.stream.Collectors;

/** A priced trip of one or more connecting flights for a whole party. */
public record Itinerary(List<PricedLeg> legs, Money baseFare, Money taxes) {

    public Itinerary {
        legs = List.copyOf(legs);
        if (legs.isEmpty()) {
            throw new IllegalArgumentException("A trip has at least one flight");
        }
    }

    public Money total() {
        return baseFare.plus(taxes);
    }

    public Instant departure() {
        return legs.getFirst().flight().departure();
    }

    public Instant arrival() {
        return legs.getLast().flight().arrival();
    }

    public Duration duration() {
        return Duration.between(departure(), arrival());
    }

    public int stops() {
        return legs.size() - 1;
    }

    public Cabin cabin() {
        return legs.getFirst().cabin();
    }

    public List<String> flightIds() {
        return legs.stream().map(leg -> leg.flight().id()).toList();
    }

    /** No worse on price, journey time and stops, and better on at least one. */
    public boolean dominates(Itinerary other) {
        int price = total().compareTo(other.total());
        int time = duration().compareTo(other.duration());
        int stops = Integer.compare(stops(), other.stops());
        return price <= 0 && time <= 0 && stops <= 0 && (price < 0 || time < 0 || stops < 0);
    }

    /** Flights with local times (a day mark when the date differs from the start), journey time, stops and price. */
    public String describe() {
        return route() + " | " + hours(duration()) + ", "
                + (stops() == 0 ? "nonstop" : stops() + (stops() == 1 ? " stop" : " stops")) + " | " + total();
    }

    public String route() {
        LocalDate start = legs.getFirst().flight().localDeparture().toLocalDate();
        return legs.stream()
                .map(leg -> leg.flight().number() + " " + leg.flight().origin().code() + " "
                        + clock(leg.flight().localDeparture(), start) + "-" + leg.flight().destination().code() + " "
                        + clock(leg.flight().localArrival(), start))
                .collect(Collectors.joining(", "));
    }

    private static String clock(ZonedDateTime time, LocalDate start) {
        long days = ChronoUnit.DAYS.between(start, time.toLocalDate());
        return time.toLocalTime() + (days == 0 ? "" : (days > 0 ? "+" : "") + days);
    }

    public static String hours(Duration duration) {
        return duration.toHours() + "h" + (duration.toMinutesPart() == 0 ? "" : " %02dm".formatted(duration.toMinutesPart()));
    }
}
