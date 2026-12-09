package com.lld.airline.flight;

import com.lld.airline.network.Seat;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;

/** Chooses seats for a party so it sits together when it can. */
public final class SeatAllocator {

    private static final Comparator<Seat> FRONT_TO_BACK = Comparator.comparingInt(Seat::row).thenComparingInt(Seat::column);

    private SeatAllocator() {
    }

    /**
     * One free seat per passenger, in passenger order: adjacent seats in one block of one row if possible, then seats
     * in one row, then the frontmost free seats. Exit rows go only to passengers allowed there. Empty when there are
     * not enough suitable seats.
     *
     * @param free        free seats in seat-map order
     * @param exitAllowed for each passenger, whether they may sit in an exit row
     */
    public static Optional<List<Seat>> together(List<Seat> free, List<Boolean> exitAllowed) {
        int count = exitAllowed.size();
        if (count == 0) {
            return Optional.of(List.of());
        }
        boolean everyoneMaySitByAnExit = !exitAllowed.contains(false);
        Map<Integer, List<Seat>> rows = new TreeMap<>();
        for (Seat seat : free) {
            if (everyoneMaySitByAnExit || !seat.exitRow()) {
                rows.computeIfAbsent(seat.row(), row -> new ArrayList<>()).add(seat);
            }
        }
        for (List<Seat> row : rows.values()) {
            Optional<List<Seat>> run = adjacentRun(row, count);
            if (run.isPresent()) {
                return run;
            }
        }
        for (List<Seat> row : rows.values()) {
            if (row.size() >= count) {
                return Optional.of(List.copyOf(row.subList(0, count)));
            }
        }
        return scattered(free, exitAllowed);
    }

    private static Optional<List<Seat>> adjacentRun(List<Seat> row, int count) {
        List<Seat> run = new ArrayList<>();
        for (Seat seat : row) {
            if (!run.isEmpty() && !run.getLast().adjacentTo(seat)) {
                run.clear();
            }
            run.add(seat);
            if (run.size() == count) {
                return Optional.of(List.copyOf(run));
            }
        }
        return Optional.empty();
    }

    /** Passengers kept out of exit rows choose first, from the other seats; the rest take what is left. */
    private static Optional<List<Seat>> scattered(List<Seat> free, List<Boolean> exitAllowed) {
        List<Seat> normal = free.stream().filter(seat -> !seat.exitRow()).toList();
        Seat[] chosen = new Seat[exitAllowed.size()];
        int next = 0;
        for (int i = 0; i < chosen.length; i++) {
            if (!exitAllowed.get(i)) {
                if (next == normal.size()) {
                    return Optional.empty();
                }
                chosen[i] = normal.get(next++);
            }
        }
        List<Seat> rest = new ArrayList<>(normal.subList(next, normal.size()));
        free.stream().filter(Seat::exitRow).forEach(rest::add);
        rest.sort(FRONT_TO_BACK);
        int nextRest = 0;
        for (int i = 0; i < chosen.length; i++) {
            if (exitAllowed.get(i)) {
                if (nextRest == rest.size()) {
                    return Optional.empty();
                }
                chosen[i] = rest.get(nextRest++);
            }
        }
        return Optional.of(List.of(chosen));
    }
}
