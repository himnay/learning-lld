package com.lld.movieticket.model;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;

/**
 * One screening. Owns the authoritative "who booked which seat" map. {@link #tryCommitSeats} is
 * the in-memory twin of a {@code UNIQUE(show_id, seat_id)} constraint: even if every lock above
 * it failed, a seat can still only be sold once.
 */
public final class Show {

    private final String id;
    private final Movie movie;
    private final Cinema cinema;
    private final Screen screen;
    private final Instant startTime;
    private final Map<SeatCategory, BigDecimal> basePrices;
    private final Map<String, String> bookedSeats = new ConcurrentHashMap<>(); // seatId -> bookingId

    public Show(String id, Movie movie, Cinema cinema, Screen screen, Instant startTime,
                Map<SeatCategory, BigDecimal> basePrices) {
        this.id = Objects.requireNonNull(id, "id");
        this.movie = Objects.requireNonNull(movie, "movie");
        this.cinema = Objects.requireNonNull(cinema, "cinema");
        this.screen = Objects.requireNonNull(screen, "screen");
        this.startTime = Objects.requireNonNull(startTime, "startTime");
        this.basePrices = new EnumMap<>(basePrices);
        for (Seat seat : screen.seats()) {
            BigDecimal price = this.basePrices.get(seat.category());
            if (price == null || price.signum() < 0) {
                throw new IllegalArgumentException("Missing or negative price for " + seat.category());
            }
        }
    }

    /** All-or-nothing: either every seat is now owned by {@code bookingId}, or none is. */
    public boolean tryCommitSeats(List<Seat> seats, String bookingId) {
        List<Seat> committed = new ArrayList<>();
        for (Seat seat : seats) {
            String owner = bookedSeats.putIfAbsent(seat.id(), bookingId);
            if (owner == null) {
                committed.add(seat);
            } else if (!owner.equals(bookingId)) {
                committed.forEach(s -> bookedSeats.remove(s.id(), bookingId)); // roll back
                return false;
            }
        }
        return true;
    }

    public void releaseSeats(List<Seat> seats, String bookingId) {
        seats.forEach(seat -> bookedSeats.remove(seat.id(), bookingId));
    }

    public boolean isBooked(String seatId) {
        return bookedSeats.containsKey(seatId);
    }

    public int bookedCount() {
        return bookedSeats.size();
    }

    public double occupancy() {
        return (double) bookedSeats.size() / screen.capacity();
    }

    public BigDecimal basePrice(SeatCategory category) {
        return basePrices.get(category);
    }

    public Instant endTime() {
        return startTime.plus(movie.duration());
    }

    public String id() {
        return id;
    }

    public Movie movie() {
        return movie;
    }

    public Cinema cinema() {
        return cinema;
    }

    public Screen screen() {
        return screen;
    }

    public Instant startTime() {
        return startTime;
    }

    @Override
    public String toString() {
        return "Show[" + id + ", " + movie.title() + " @ " + cinema.name() + "/" + screen.name() + ", " + startTime + "]";
    }
}
