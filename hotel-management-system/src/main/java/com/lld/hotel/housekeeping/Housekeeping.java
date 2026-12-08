package com.lld.hotel.housekeeping;

import com.lld.hotel.HotelException;
import com.lld.hotel.model.Room;

import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * The cleaning queue. Rooms join when they become dirty (a guest left, or a repair finished) and attendants
 * take the most urgent one; among equally urgent rooms, the one that has waited longest. Urgency changes all
 * day as guests arrive, so it is worked out when an attendant asks instead of being stored in a priority
 * queue that would go stale.
 */
public final class Housekeeping {

    private final LinkedHashSet<Room> queue = new LinkedHashSet<>();
    private final Map<String, String> cleaning = new HashMap<>();

    public synchronized void needsCleaning(Room room) {
        queue.add(room);
    }

    /**
     * Gives the attendant the most urgent dirty room and marks it as being cleaned. {@code urgencyByType}
     * maps room type code to urgency (higher first); it is computed by the caller beforehand so that no other
     * lock is ever taken while this one is held.
     */
    public synchronized Optional<Room> startNext(String attendant, Map<String, Integer> urgencyByType) {
        while (true) {
            Room best = null;
            int bestUrgency = Integer.MIN_VALUE;
            for (Room room : queue) {
                int urgency = urgencyByType.getOrDefault(room.type().code(), 0);
                if (urgency > bestUrgency) {
                    best = room;
                    bestUrgency = urgency;
                }
            }
            if (best == null) {
                return Optional.empty();
            }
            queue.remove(best);
            if (best.startCleaning()) {
                cleaning.put(best.number(), attendant);
                return Optional.of(best);
            }
            // The room changed meanwhile (it went out of order): drop it and look again.
        }
    }

    public synchronized void finish(Room room) {
        if (!room.finishCleaning()) {
            throw new HotelException("Room " + room.number() + " is not being cleaned");
        }
        cleaning.remove(room.number());
    }

    public synchronized List<String> queue() {
        return queue.stream().map(Room::number).toList();
    }

    public synchronized Optional<String> attendantFor(String roomNumber) {
        return Optional.ofNullable(cleaning.get(roomNumber));
    }
}
