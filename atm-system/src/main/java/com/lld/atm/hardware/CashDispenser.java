package com.lld.atm.hardware;

import com.lld.atm.model.Money;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.Optional;
import java.util.TreeMap;
import java.util.stream.Collectors;

/**
 * Cassettes of notes plus counters for reconciliation: every note loaded is either still in a cassette, was
 * taken by a customer, or was retracted into the purge bin. Not thread-safe: owned and locked by one ATM.
 */
public final class CashDispenser {

    private final DispenseStrategy strategy;
    private final int maxNotesPerWithdrawal;
    private final NavigableMap<Integer, Integer> cassettes = new TreeMap<>();
    private final Map<Integer, Integer> loaded = descending();
    private final Map<Integer, Integer> paidOut = descending();
    private final Map<Integer, Integer> retracted = descending();
    private String fault;
    private int jamAfterNotes = -1;

    public CashDispenser(DispenseStrategy strategy, int maxNotesPerWithdrawal) {
        this.strategy = strategy;
        this.maxNotesPerWithdrawal = maxNotesPerWithdrawal;
    }

    public void load(int denomination, int notes) {
        if (denomination <= 0 || notes <= 0) {
            throw new IllegalArgumentException("Load a positive number of notes of a positive denomination");
        }
        cassettes.merge(denomination, notes, Integer::sum);
        loaded.merge(denomination, notes, Integer::sum);
    }

    /** Healthy and holding at least one note. */
    public boolean isAvailable() {
        return fault == null && cassettes.values().stream().anyMatch(notes -> notes > 0);
    }

    public Optional<String> fault() {
        return Optional.ofNullable(fault);
    }

    public Optional<Map<Integer, Integer>> plan(int amount) {
        return strategy.plan(amount, Collections.unmodifiableNavigableMap(cassettes), maxNotesPerWithdrawal);
    }

    /** The closest amounts below and above {@code amount} (at most {@code maxAmount}) the machine can pay now. */
    public List<Integer> nearestPayable(int amount, int maxAmount) {
        int unit = cassettes.entrySet().stream()
                .filter(cassette -> cassette.getValue() > 0)
                .map(Map.Entry::getKey)
                .reduce(0, MinCostStrategy::gcd);
        List<Integer> result = new ArrayList<>();
        if (unit == 0) {
            return result;
        }
        for (int lower = ((amount - 1) / unit) * unit; lower >= unit; lower -= unit) {
            if (plan(lower).isPresent()) {
                result.add(lower);
                break;
            }
        }
        for (int higher = (amount / unit + 1) * unit; higher <= maxAmount; higher += unit) {
            if (plan(higher).isPresent()) {
                result.add(higher);
                break;
            }
        }
        return result;
    }

    /** Counts out the plan. A jam stops it early, faults the dispenser and returns the notes that came out. */
    public Map<Integer, Integer> dispense(Map<Integer, Integer> plan) {
        if (fault != null) {
            throw new IllegalStateException("The dispenser is out of order: " + fault);
        }
        Map<Integer, Integer> out = descending();
        int count = 0;
        Map<Integer, Integer> ordered = descending();
        ordered.putAll(plan);
        counting:
        for (Map.Entry<Integer, Integer> line : ordered.entrySet()) {
            int denomination = line.getKey();
            for (int i = 0; i < line.getValue(); i++) {
                if (count == jamAfterNotes) {
                    fault = "note jam";
                    jamAfterNotes = -1;
                    break counting;
                }
                if (cassettes.getOrDefault(denomination, 0) == 0) {
                    fault = "cassette of " + denomination + " is empty";
                    break counting;
                }
                cassettes.merge(denomination, -1, Integer::sum);
                out.merge(denomination, 1, Integer::sum);
                paidOut.merge(denomination, 1, Integer::sum);
                count++;
            }
        }
        return out;
    }

    /** Notes left in the tray are pulled back into the purge bin; they never go back into a cassette. */
    public void retract(Map<Integer, Integer> notes) {
        notes.forEach((denomination, count) -> retracted.merge(denomination, count, Integer::sum));
    }

    /** Simulation: the next dispense jams after this many notes. */
    public void jamAfter(int notes) {
        jamAfterNotes = notes;
    }

    public void clearFault() {
        fault = null;
    }

    public Map<Integer, Integer> notesLeft() {
        Map<Integer, Integer> copy = descending();
        copy.putAll(cassettes);
        return copy;
    }

    public Map<Integer, Integer> notesLoaded() {
        return copy(loaded);
    }

    /** Notes that left the cassettes, including those later retracted. */
    public Map<Integer, Integer> notesPaidOut() {
        return copy(paidOut);
    }

    public Map<Integer, Integer> notesRetracted() {
        return copy(retracted);
    }

    public static Money valueOf(Map<Integer, Integer> notes) {
        return Money.ofUnits(notes.entrySet().stream().mapToLong(e -> (long) e.getKey() * e.getValue()).sum());
    }

    /** "2 x 50, 1 x 20". */
    public static String describe(Map<Integer, Integer> notes) {
        Map<Integer, Integer> ordered = descending();
        ordered.putAll(notes);
        return ordered.entrySet().stream()
                .filter(e -> e.getValue() > 0)
                .map(e -> e.getValue() + " x " + e.getKey())
                .collect(Collectors.joining(", "));
    }

    private static Map<Integer, Integer> descending() {
        return new TreeMap<>(Comparator.reverseOrder());
    }

    private static Map<Integer, Integer> copy(Map<Integer, Integer> source) {
        Map<Integer, Integer> copy = descending();
        copy.putAll(source);
        return copy;
    }
}
