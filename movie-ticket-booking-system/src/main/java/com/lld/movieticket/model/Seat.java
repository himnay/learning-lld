package com.lld.movieticket.model;

import java.util.Objects;

/** A physical seat of a screen. Per-show state (held / booked) lives elsewhere, not on the seat. */
public record Seat(String id, String row, int number, SeatCategory category) {

    public Seat {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(row, "row");
        Objects.requireNonNull(category, "category");
    }
}
