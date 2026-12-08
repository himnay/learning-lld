package com.lld.movieticket.model;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/** Auditorium with a fixed seat map. Immutable after construction, so safe to share. */
public final class Screen {

    private final String id;
    private final String name;
    private final List<Seat> seats;
    private final Map<String, Seat> seatsById = new LinkedHashMap<>();

    public Screen(String id, String name, List<Seat> seats) {
        this.id = Objects.requireNonNull(id, "id");
        this.name = Objects.requireNonNull(name, "name");
        this.seats = List.copyOf(seats);
        for (Seat seat : this.seats) {
            if (seatsById.putIfAbsent(seat.id(), seat) != null) {
                throw new IllegalArgumentException("Duplicate seat " + seat.id());
            }
        }
    }

    /** Rows A, B, C...; the last {@code premiumRows} rows are PREMIUM, the rest REGULAR. */
    public static Screen of(String id, String name, int rows, int seatsPerRow, int premiumRows) {
        if (rows < 1 || rows > 26 || seatsPerRow < 1 || premiumRows < 0 || premiumRows > rows) {
            throw new IllegalArgumentException("Invalid layout");
        }
        List<Seat> seats = new ArrayList<>();
        for (int r = 0; r < rows; r++) {
            String row = String.valueOf((char) ('A' + r));
            SeatCategory category = r >= rows - premiumRows ? SeatCategory.PREMIUM : SeatCategory.REGULAR;
            for (int n = 1; n <= seatsPerRow; n++) {
                seats.add(new Seat(row + n, row, n, category));
            }
        }
        return new Screen(id, name, seats);
    }

    public Optional<Seat> seat(String seatId) {
        return Optional.ofNullable(seatsById.get(seatId));
    }

    public String id() {
        return id;
    }

    public String name() {
        return name;
    }

    public List<Seat> seats() {
        return seats;
    }

    public int capacity() {
        return seats.size();
    }
}
