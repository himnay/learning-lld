package com.lld.atm.hardware;

import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.Optional;
import java.util.TreeMap;

/**
 * Bounded change-making by dynamic programming: finds the cheapest combination that respects how many notes
 * each cassette holds, so it never misses an amount the machine can pay. Amounts are counted in steps of the
 * greatest common divisor of the denominations (10 for 50/20/10), which keeps the table small:
 * O(denominations x steps x notes per cassette), a few thousand operations for an ATM.
 */
public final class MinCostStrategy implements DispenseStrategy {

    /** Cost of paying one note of {@code denomination} from a cassette that holds {@code notesLoaded}. */
    @FunctionalInterface
    public interface NoteCost {
        long of(int denomination, int notesLoaded);
    }

    private static final long UNREACHABLE = Long.MAX_VALUE / 4;
    private static final NoteCost ONE_PER_NOTE = (denomination, notesLoaded) -> 1;

    private final NoteCost cost;

    public MinCostStrategy(NoteCost cost) {
        this.cost = cost;
    }

    /** Fewest notes: faster to count out, and the presenter holds a limited stack. */
    public static MinCostStrategy fewestNotes() {
        return new MinCostStrategy(ONE_PER_NOTE);
    }

    /**
     * Notes from emptier cassettes cost more, so cassettes run down evenly and the machine keeps being able to
     * pay most amounts until the next refill.
     */
    public static MinCostStrategy evenWear() {
        return new MinCostStrategy((denomination, notesLoaded) -> 1 + 1_000L / Math.max(1, notesLoaded));
    }

    @Override
    public Optional<Map<Integer, Integer>> plan(int amount, NavigableMap<Integer, Integer> loaded, int maxNotes) {
        Optional<Map<Integer, Integer>> best = solve(amount, loaded, cost);
        if (best.isPresent() && notes(best.get()) > maxNotes && cost != ONE_PER_NOTE) {
            best = solve(amount, loaded, ONE_PER_NOTE); // the fewest-notes plan is the last chance to fit
        }
        return best.filter(plan -> notes(plan) <= maxNotes);
    }

    private static Optional<Map<Integer, Integer>> solve(int amount, NavigableMap<Integer, Integer> loaded, NoteCost cost) {
        List<Integer> denominations = loaded.entrySet().stream()
                .filter(cassette -> cassette.getValue() > 0)
                .map(Map.Entry::getKey)
                .toList();
        if (amount <= 0 || denominations.isEmpty()) {
            return Optional.empty();
        }
        int unit = denominations.stream().reduce(0, MinCostStrategy::gcd);
        if (amount % unit != 0) {
            return Optional.empty();
        }
        int target = amount / unit;
        long[] best = new long[target + 1];
        int[] notes = new int[target + 1];
        Arrays.fill(best, UNREACHABLE);
        best[0] = 0;
        int[][] used = new int[denominations.size()][target + 1]; // notes of denomination i used to reach a total
        for (int i = 0; i < denominations.size(); i++) {
            int denomination = denominations.get(i);
            int step = denomination / unit;
            int available = loaded.get(denomination);
            long noteCost = cost.of(denomination, available);
            long[] nextBest = new long[target + 1];
            int[] nextNotes = new int[target + 1];
            Arrays.fill(nextBest, UNREACHABLE);
            for (int from = 0; from <= target; from++) {
                if (best[from] == UNREACHABLE) {
                    continue;
                }
                for (int k = 0; k <= available && from + k * step <= target; k++) {
                    int to = from + k * step;
                    long total = best[from] + k * noteCost;
                    int count = notes[from] + k;
                    if (total < nextBest[to] || (total == nextBest[to] && count < nextNotes[to])) {
                        nextBest[to] = total;
                        nextNotes[to] = count;
                        used[i][to] = k;
                    }
                }
            }
            best = nextBest;
            notes = nextNotes;
        }
        if (best[target] == UNREACHABLE) {
            return Optional.empty();
        }
        Map<Integer, Integer> plan = new TreeMap<>(Comparator.reverseOrder());
        int remaining = target;
        for (int i = denominations.size() - 1; i >= 0; i--) {
            int k = used[i][remaining];
            if (k > 0) {
                plan.put(denominations.get(i), k);
            }
            remaining -= k * (denominations.get(i) / unit);
        }
        return Optional.of(plan);
    }

    static int notes(Map<Integer, Integer> plan) {
        return plan.values().stream().mapToInt(Integer::intValue).sum();
    }

    static int gcd(int a, int b) {
        return b == 0 ? a : gcd(b, a % b);
    }
}
