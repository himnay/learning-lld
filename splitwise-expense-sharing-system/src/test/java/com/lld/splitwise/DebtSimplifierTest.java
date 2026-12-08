package com.lld.splitwise;

import com.lld.splitwise.model.Money;
import com.lld.splitwise.model.Transaction;
import com.lld.splitwise.simplify.GreedyDebtSimplifier;
import com.lld.splitwise.simplify.OptimalDebtSimplifier;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

import static org.assertj.core.api.Assertions.assertThat;

class DebtSimplifierTest {

    private final GreedyDebtSimplifier greedy = new GreedyDebtSimplifier();
    private final OptimalDebtSimplifier optimal = new OptimalDebtSimplifier(16);

    @Test
    @DisplayName("Optimal finds fewer payments than greedy on a known case")
    void optimalFindsFewerPaymentsThanGreedyOnAKnownCase() {
        // Given
        // {A:+10, E:-10} and {B:+9, C:+8, D:-17} are independent zero-sum groups: 1 + 2 = 3 payments.
        // Greedy pairs the largest creditor with the largest debtor (A with D) and needs 4.
        Map<String, Money> balances = Map.of(
                "A", Money.of("10"), "B", Money.of("9"), "C", Money.of("8"),
                "D", Money.of("-17"), "E", Money.of("-10"));

        // When
        List<Transaction> greedyPlan = greedy.simplify(balances);
        List<Transaction> optimalPlan = optimal.simplify(balances);

        // Then
        assertThat(greedyPlan).hasSize(4);
        assertThat(optimalPlan).hasSize(3);
        assertSettles(balances, greedyPlan);
        assertSettles(balances, optimalPlan);
    }

    @Test
    @DisplayName("Random balances always settle and optimal is never worse")
    void randomBalancesAlwaysSettleAndOptimalIsNeverWorse() {
        // Given
        Random random = new Random(42);

        // When / Then
        for (int round = 0; round < 300; round++) {
            int people = 2 + random.nextInt(9);
            Map<String, Money> balances = new LinkedHashMap<>();
            long sum = 0;
            for (int i = 0; i < people - 1; i++) {
                long cents = (random.nextInt(21) - 10) * 100L; // small values create many zero-sum subsets
                balances.put("P" + i, Money.ofCents(cents));
                sum += cents;
            }
            balances.put("P" + (people - 1), Money.ofCents(-sum));
            long nonZero = balances.values().stream().filter(m -> !m.isZero()).count();

            List<Transaction> greedyPlan = greedy.simplify(balances);
            List<Transaction> optimalPlan = optimal.simplify(balances);

            assertSettles(balances, greedyPlan);
            assertSettles(balances, optimalPlan);
            assertThat(optimalPlan.size()).isLessThanOrEqualTo(greedyPlan.size());
            assertThat((long) optimalPlan.size()).isLessThanOrEqualTo(Math.max(0, nonZero - 1));
        }
    }

    @Test
    @DisplayName("Falls back to greedy above the size limit")
    void fallsBackToGreedyAboveTheSizeLimit() {
        // Given
        Map<String, Money> balances = Map.of(
                "A", Money.of("10"), "B", Money.of("9"), "C", Money.of("8"),
                "D", Money.of("-17"), "E", Money.of("-10"));

        // When / Then
        assertThat(new OptimalDebtSimplifier(3).simplify(balances)).hasSize(4);
    }

    @Test
    @DisplayName("Nothing to settle means no payments")
    void nothingToSettleMeansNoPayments() {
        // When / Then
        assertThat(optimal.simplify(Map.of("A", Money.ZERO))).isEmpty();
        assertThat(greedy.simplify(Map.of())).isEmpty();
    }

    /** Applying the payments must bring every balance to exactly zero, using only positive payments. */
    static void assertSettles(Map<String, Money> balances, List<Transaction> payments) {
        Map<String, Long> remaining = new HashMap<>();
        balances.forEach((user, money) -> remaining.put(user, money.cents()));
        for (Transaction payment : payments) {
            assertThat(payment.amount().isPositive()).isTrue();
            remaining.merge(payment.from(), payment.amount().cents(), Long::sum);
            remaining.merge(payment.to(), -payment.amount().cents(), Long::sum);
        }
        assertThat(remaining.values()).allMatch(cents -> cents == 0);
    }
}
