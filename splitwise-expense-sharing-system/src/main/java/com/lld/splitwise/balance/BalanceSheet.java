package com.lld.splitwise.balance;

import com.lld.splitwise.model.Expense;
import com.lld.splitwise.model.ExpenseKind;
import com.lld.splitwise.model.Money;
import com.lld.splitwise.model.Split;
import com.lld.splitwise.model.Transaction;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Pairwise debts, netted so that for any pair at most one direction is non-zero.
 * {@code owes[a][b]} = amount a owes b. Not thread-safe: guarded by the owning group's lock.
 */
public final class BalanceSheet {

    private final Map<String, Map<String, Money>> owes = new HashMap<>();

    /** Rebuilds balances from the ledger. Used to verify the incremental sheet (and after a crash). */
    public static BalanceSheet replay(List<Expense> ledger) {
        BalanceSheet sheet = new BalanceSheet();
        ledger.forEach(sheet::apply);
        return sheet;
    }

    /** Every participant other than the payer now owes the payer their split (negated for reversals). */
    public void apply(Expense expense) {
        boolean reverse = expense.kind() == ExpenseKind.REVERSAL;
        for (Split split : expense.splits()) {
            if (!split.userId().equals(expense.paidBy())) {
                record(split.userId(), expense.paidBy(), reverse ? split.amount().negate() : split.amount());
            }
        }
    }

    /** {@code debtor} now owes {@code creditor} {@code amount} more (negative amount flips the direction). */
    public void record(String debtor, String creditor, Money amount) {
        if (debtor.equals(creditor) || amount.isZero()) {
            return;
        }
        if (amount.isNegative()) {
            record(creditor, debtor, amount.negate());
            return;
        }
        Money reverse = get(creditor, debtor);
        if (reverse.isPositive()) {
            Money offset = reverse.min(amount);
            set(creditor, debtor, reverse.minus(offset));
            amount = amount.minus(offset);
        }
        if (amount.isPositive()) {
            set(debtor, creditor, get(debtor, creditor).plus(amount));
        }
    }

    /** Net amount {@code debtor} owes {@code creditor} (negative if it is the other way round). */
    public Money netOwed(String debtor, String creditor) {
        return get(debtor, creditor).minus(get(creditor, debtor));
    }

    /** Per user: positive = is owed money, negative = owes money. Always sums to zero. */
    public Map<String, Money> netBalances() {
        Map<String, Money> net = new TreeMap<>();
        owes.forEach((debtor, creditors) -> creditors.forEach((creditor, amount) -> {
            net.merge(creditor, amount, Money::plus);
            net.merge(debtor, amount.negate(), Money::plus);
        }));
        net.values().removeIf(Money::isZero);
        return net;
    }

    public List<Transaction> debts() {
        List<Transaction> debts = new ArrayList<>();
        owes.forEach((debtor, creditors) -> creditors.forEach((creditor, amount) ->
                debts.add(new Transaction(debtor, creditor, amount))));
        return debts;
    }

    public boolean hasOpenBalance(String userId) {
        if (!owes.getOrDefault(userId, Map.of()).isEmpty()) {
            return true;
        }
        return owes.values().stream().anyMatch(creditors -> creditors.containsKey(userId));
    }

    private Money get(String debtor, String creditor) {
        return owes.getOrDefault(debtor, Map.of()).getOrDefault(creditor, Money.ZERO);
    }

    private void set(String debtor, String creditor, Money amount) {
        if (amount.isZero()) {
            Map<String, Money> creditors = owes.get(debtor);
            if (creditors != null) {
                creditors.remove(creditor);
                if (creditors.isEmpty()) {
                    owes.remove(debtor);
                }
            }
        } else {
            owes.computeIfAbsent(debtor, d -> new HashMap<>()).put(creditor, amount);
        }
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof BalanceSheet other && owes.equals(other.owes);
    }

    @Override
    public int hashCode() {
        return owes.hashCode();
    }
}
