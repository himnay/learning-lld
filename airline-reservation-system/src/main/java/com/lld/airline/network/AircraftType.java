package com.lld.airline.network;

import com.lld.airline.model.Cabin;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * An aircraft's seat map, front to back and left to right, and how many lap infants it may carry (one per spare
 * oxygen mask).
 */
public record AircraftType(String name, List<Seat> seats, int infantLimit) {

    public AircraftType {
        seats = List.copyOf(seats);
        Set<String> codes = new HashSet<>();
        for (Seat seat : seats) {
            if (!codes.add(seat.code())) {
                throw new IllegalArgumentException("Seat " + seat.code() + " appears twice");
            }
        }
        if (infantLimit < 0) {
            throw new IllegalArgumentException("The infant limit cannot be negative");
        }
    }

    public List<Seat> seats(Cabin cabin) {
        return seats.stream().filter(seat -> seat.cabin() == cabin).toList();
    }

    public int capacity(Cabin cabin) {
        return (int) seats.stream().filter(seat -> seat.cabin() == cabin).count();
    }

    public Optional<Seat> seat(String code) {
        return seats.stream().filter(seat -> seat.code().equals(code)).findFirst();
    }

    public static Builder builder(String name) {
        return new Builder(name);
    }

    /** Builds a seat map from cabin layouts such as "ABC|DEF", where '|' is an aisle. */
    public static final class Builder {

        private record CabinRows(Cabin cabin, int firstRow, int lastRow, String layout) {
        }

        private final String name;
        private final List<CabinRows> cabins = new ArrayList<>();
        private final Set<Integer> exitRows = new HashSet<>();
        private Integer infantLimit;

        private Builder(String name) {
            this.name = name;
        }

        public Builder cabin(Cabin cabin, int firstRow, int lastRow, String layout) {
            cabins.add(new CabinRows(cabin, firstRow, lastRow, layout));
            return this;
        }

        public Builder exitRows(int... rows) {
            for (int row : rows) {
                exitRows.add(row);
            }
            return this;
        }

        public Builder infantLimit(int limit) {
            this.infantLimit = limit;
            return this;
        }

        public AircraftType build() {
            List<Seat> seats = new ArrayList<>();
            for (CabinRows rows : cabins) {
                String[] blocks = rows.layout().split("\\|");
                for (int row = rows.firstRow(); row <= rows.lastRow(); row++) {
                    int column = 0;
                    for (int b = 0; b < blocks.length; b++) {
                        String block = blocks[b];
                        for (int i = 0; i < block.length(); i++) {
                            boolean window = (b == 0 && i == 0) || (b == blocks.length - 1 && i == block.length() - 1);
                            boolean aisle = (i == block.length() - 1 && b < blocks.length - 1) || (i == 0 && b > 0);
                            SeatPosition position = window ? SeatPosition.WINDOW
                                    : aisle ? SeatPosition.AISLE : SeatPosition.MIDDLE;
                            char letter = block.charAt(i);
                            seats.add(new Seat(row + String.valueOf(letter), row, letter, b, column++, rows.cabin(),
                                    position, exitRows.contains(row)));
                        }
                    }
                }
            }
            return new AircraftType(name, seats, infantLimit != null ? infantLimit : Math.max(1, seats.size() / 10));
        }
    }
}
