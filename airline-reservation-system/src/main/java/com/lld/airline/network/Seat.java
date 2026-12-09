package com.lld.airline.network;

import com.lld.airline.model.Cabin;

/**
 * A seat such as "12A": its row and letter, which block of seats between aisles it is in, its column counted from the
 * left, its cabin and position, and whether it is in an exit row.
 */
public record Seat(String code, int row, char letter, int block, int column, Cabin cabin, SeatPosition position,
                   boolean exitRow) {

    /** Side by side: same row, same block, neighbouring columns. Seats across an aisle are not adjacent. */
    public boolean adjacentTo(Seat other) {
        return row == other.row && block == other.block && Math.abs(column - other.column) == 1;
    }
}
