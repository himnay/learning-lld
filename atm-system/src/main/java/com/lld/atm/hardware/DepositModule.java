package com.lld.atm.hardware;

import com.lld.atm.model.Money;
import com.lld.atm.model.Note;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/** Note validator and deposit bin. Not thread-safe: owned and locked by one ATM. */
public final class DepositModule {

    /** What the validator made of a stack of notes. */
    public record Count(Map<Integer, Integer> accepted, List<Note> rejected) {

        public Count {
            accepted = Map.copyOf(accepted);
            rejected = List.copyOf(rejected);
        }

        public int notes() {
            return accepted.values().stream().mapToInt(Integer::intValue).sum();
        }

        public Money total() {
            return CashDispenser.valueOf(accepted);
        }
    }

    private final Set<Integer> denominations;
    private final int capacity;
    private final Map<Integer, Integer> bin = new TreeMap<>(Comparator.reverseOrder());
    private int stored;

    public DepositModule(Set<Integer> denominations, int capacityNotes) {
        this.denominations = Set.copyOf(denominations);
        this.capacity = capacityNotes;
    }

    /** Accepts genuine notes of known denominations; everything else is handed back. */
    public Count count(List<Note> notes) {
        Map<Integer, Integer> accepted = new TreeMap<>(Comparator.reverseOrder());
        List<Note> rejected = new ArrayList<>();
        for (Note note : notes) {
            if (note.genuine() && denominations.contains(note.denomination())) {
                accepted.merge(note.denomination(), 1, Integer::sum);
            } else {
                rejected.add(note);
            }
        }
        return new Count(accepted, rejected);
    }

    public boolean isAvailable() {
        return stored < capacity;
    }

    public boolean hasRoomFor(int notes) {
        return stored + notes <= capacity;
    }

    public void store(Map<Integer, Integer> notes) {
        int count = notes.values().stream().mapToInt(Integer::intValue).sum();
        if (!hasRoomFor(count)) {
            throw new IllegalStateException("The deposit bin is full");
        }
        notes.forEach((denomination, n) -> bin.merge(denomination, n, Integer::sum));
        stored += count;
    }

    /** Empties the bin for the cash-in-transit crew. */
    public Map<Integer, Integer> collect() {
        Map<Integer, Integer> collected = new TreeMap<>(Comparator.reverseOrder());
        collected.putAll(bin);
        bin.clear();
        stored = 0;
        return collected;
    }

    public int notesStored() {
        return stored;
    }
}
