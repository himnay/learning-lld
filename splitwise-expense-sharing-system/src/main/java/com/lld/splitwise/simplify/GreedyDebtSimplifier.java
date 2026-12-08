package com.lld.splitwise.simplify;

import com.lld.splitwise.model.Money;
import com.lld.splitwise.model.Transaction;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;

/**
 * Repeatedly matches the largest creditor with the largest debtor. O(n log n), at most n-1
 * payments (each step settles at least one person), but not always the minimum.
 */
public final class GreedyDebtSimplifier implements DebtSimplifier {

    private record Party(String userId, long cents) {
    }

    private static final Comparator<Party> LARGEST_FIRST =
            Comparator.comparingLong(Party::cents).reversed().thenComparing(Party::userId);

    @Override
    public List<Transaction> simplify(Map<String, Money> netBalances) {
        PriorityQueue<Party> creditors = new PriorityQueue<>(LARGEST_FIRST);
        PriorityQueue<Party> debtors = new PriorityQueue<>(LARGEST_FIRST);
        long total = 0;
        for (Map.Entry<String, Money> entry : netBalances.entrySet()) {
            long cents = entry.getValue().cents();
            total += cents;
            if (cents > 0) {
                creditors.add(new Party(entry.getKey(), cents));
            } else if (cents < 0) {
                debtors.add(new Party(entry.getKey(), -cents));
            }
        }
        if (total != 0) {
            throw new IllegalArgumentException("Balances must sum to zero, got " + Money.ofCents(total));
        }
        List<Transaction> payments = new ArrayList<>();
        while (!creditors.isEmpty() && !debtors.isEmpty()) {
            Party creditor = creditors.poll();
            Party debtor = debtors.poll();
            long amount = Math.min(creditor.cents(), debtor.cents());
            payments.add(new Transaction(debtor.userId(), creditor.userId(), Money.ofCents(amount)));
            if (creditor.cents() > amount) {
                creditors.add(new Party(creditor.userId(), creditor.cents() - amount));
            }
            if (debtor.cents() > amount) {
                debtors.add(new Party(debtor.userId(), debtor.cents() - amount));
            }
        }
        return payments;
    }
}
