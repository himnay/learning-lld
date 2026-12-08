package com.lld.atm.hardware;

import java.util.Comparator;
import java.util.Map;
import java.util.NavigableMap;
import java.util.Optional;
import java.util.TreeMap;

/**
 * Largest notes first. Optimal for full cassettes of a canonical set like 100/50/20/10, but it gives up on
 * amounts it could pay once a cassette runs low: with one 50 and three 20s it cannot make 60 (it takes the 50
 * and is stuck with 10). Kept as the baseline that motivates {@link MinCostStrategy}.
 */
public final class GreedyStrategy implements DispenseStrategy {

    @Override
    public Optional<Map<Integer, Integer>> plan(int amount, NavigableMap<Integer, Integer> loaded, int maxNotes) {
        Map<Integer, Integer> plan = new TreeMap<>(Comparator.reverseOrder());
        int remaining = amount;
        int notes = 0;
        for (Map.Entry<Integer, Integer> cassette : loaded.descendingMap().entrySet()) {
            int take = Math.min(cassette.getValue(), remaining / cassette.getKey());
            if (take > 0) {
                plan.put(cassette.getKey(), take);
                remaining -= take * cassette.getKey();
                notes += take;
            }
        }
        return amount > 0 && remaining == 0 && notes <= maxNotes ? Optional.of(plan) : Optional.empty();
    }
}
