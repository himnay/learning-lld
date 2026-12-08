package com.lld.hotel.booking;

import com.lld.hotel.model.Feature;
import com.lld.hotel.model.Room;

import java.util.Comparator;
import java.util.List;
import java.util.Set;

/**
 * Ranks the clean, empty rooms of one type for an arriving guest; the first one still free is used.
 * A strategy, so a hotel can rank by other rules (rooms near the lift for guests with mobility needs,
 * spreading wear, keeping a floor closed off-season) without touching check-in.
 */
@FunctionalInterface
public interface RoomAssigner {

    List<Room> rank(List<Room> candidates, Set<Feature> preferences);

    /** Most preferences met first, then the lowest room number, so assignment is predictable. */
    static RoomAssigner preferencesFirst() {
        return (candidates, preferences) -> candidates.stream()
                .sorted(Comparator.comparingLong((Room room) -> preferences.stream().filter(room::has).count())
                        .reversed()
                        .thenComparing(Room::number))
                .toList();
    }
}
