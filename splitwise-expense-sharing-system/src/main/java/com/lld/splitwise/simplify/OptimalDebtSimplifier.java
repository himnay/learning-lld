package com.lld.splitwise.simplify;

import com.lld.splitwise.model.Money;
import com.lld.splitwise.model.Transaction;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Minimum number of payments. With k people owing or owed, a zero-sum group of size s needs s-1
 * payments, so minimum payments = k - (max number of disjoint zero-sum groups). Finding that is
 * NP-hard in general (subset sum), so this runs an O(2^k * k) bitmask DP and falls back to greedy
 * above {@code maxPeople}.
 *
 * <p>dp[mask] = the most zero-sum prefixes any ordering of {@code mask} can have
 * = max over i of dp[mask without i], plus 1 if sum(mask) == 0. The best ordering is rebuilt,
 * cut into zero-sum segments, and each segment is settled greedily (s-1 payments each).
 */
public final class OptimalDebtSimplifier implements DebtSimplifier {

    private final int maxPeople;
    private final DebtSimplifier fallback = new GreedyDebtSimplifier();

    public OptimalDebtSimplifier(int maxPeople) {
        if (maxPeople < 1 || maxPeople > 25) {
            throw new IllegalArgumentException("maxPeople must be 1..25");
        }
        this.maxPeople = maxPeople;
    }

    @Override
    public List<Transaction> simplify(Map<String, Money> netBalances) {
        Map<String, Money> nonZero = new TreeMap<>();
        netBalances.forEach((user, amount) -> {
            if (!amount.isZero()) {
                nonZero.put(user, amount);
            }
        });
        int k = nonZero.size();
        if (k == 0) {
            return List.of();
        }
        if (k > maxPeople) {
            return fallback.simplify(nonZero);
        }
        List<String> users = new ArrayList<>(nonZero.keySet());
        long[] balance = users.stream().mapToLong(u -> nonZero.get(u).cents()).toArray();

        int full = (1 << k) - 1;
        long[] sum = new long[1 << k];
        int[] dp = new int[1 << k];
        for (int mask = 1; mask <= full; mask++) {
            int lowest = Integer.numberOfTrailingZeros(mask);
            sum[mask] = sum[mask & (mask - 1)] + balance[lowest];
            int best = 0;
            for (int rest = mask; rest != 0; rest &= rest - 1) {
                int i = Integer.numberOfTrailingZeros(rest);
                best = Math.max(best, dp[mask ^ (1 << i)]);
            }
            dp[mask] = best + (sum[mask] == 0 ? 1 : 0);
        }
        if (sum[full] != 0) {
            throw new IllegalArgumentException("Balances must sum to zero");
        }

        // Rebuild an optimal ordering from the back: the last element i of mask must satisfy
        // dp[mask without i] == dp[mask] - (sum[mask] == 0 ? 1 : 0).
        int[] order = new int[k];
        int position = k - 1;
        for (int mask = full; mask != 0; ) {
            int target = dp[mask] - (sum[mask] == 0 ? 1 : 0);
            for (int rest = mask; rest != 0; rest &= rest - 1) {
                int i = Integer.numberOfTrailingZeros(rest);
                if (dp[mask ^ (1 << i)] == target) {
                    order[position--] = i;
                    mask ^= 1 << i;
                    break;
                }
            }
        }

        // Cut at zero prefixes; each segment sums to zero and is settled on its own.
        List<Transaction> payments = new ArrayList<>();
        Map<String, Money> segment = new LinkedHashMap<>();
        long prefix = 0;
        for (int index : order) {
            segment.put(users.get(index), Money.ofCents(balance[index]));
            prefix += balance[index];
            if (prefix == 0) {
                payments.addAll(fallback.simplify(segment));
                segment = new LinkedHashMap<>();
            }
        }
        return payments;
    }
}
