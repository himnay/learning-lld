package com.lld.airline.flight;

import com.lld.airline.network.Airport;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZonedDateTime;

/**
 * One departure of a flight number. Times are instants, so durations and connections are right across time zones;
 * {@code date} is the local departure date at the origin, which together with the number identifies the flight.
 */
public record Flight(String number, LocalDate date, Airport origin, Airport destination, Instant departure,
                     Instant arrival) {

    public Flight {
        if (number == null || number.isBlank()) {
            throw new IllegalArgumentException("A flight needs a number");
        }
        if (origin.equals(destination)) {
            throw new IllegalArgumentException("A flight must go somewhere else");
        }
        if (!arrival.isAfter(departure)) {
            throw new IllegalArgumentException("A flight must land after it leaves");
        }
    }

    /** A flight leaving at a local time at its origin and flying for {@code duration}. */
    public static Flight of(String number, Airport origin, Airport destination, LocalDateTime localDeparture,
                            Duration duration) {
        Instant departure = localDeparture.atZone(origin.zone()).toInstant();
        return new Flight(number, localDeparture.toLocalDate(), origin, destination, departure, departure.plus(duration));
    }

    /** The number and the local departure date, such as "101/2026-12-20": the same number flies every day. */
    public String id() {
        return number + "/" + date;
    }

    public Duration duration() {
        return Duration.between(departure, arrival);
    }

    public ZonedDateTime localDeparture() {
        return departure.atZone(origin.zone());
    }

    public ZonedDateTime localArrival() {
        return arrival.atZone(destination.zone());
    }

    public double distanceKm() {
        return origin.distanceKm(destination);
    }
}
