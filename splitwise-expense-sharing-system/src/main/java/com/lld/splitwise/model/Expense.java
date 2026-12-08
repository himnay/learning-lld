package com.lld.splitwise.model;

import java.time.Instant;
import java.util.List;
import java.util.Objects;

/** Immutable ledger entry. Balances are a pure function of the list of entries (event sourcing). */
public record Expense(
        String id,
        String groupId,
        String description,
        String paidBy,
        Money amount,
        SplitType splitType,
        List<Split> splits,
        ExpenseKind kind,
        String reversalOf,
        Instant createdAt) {

    public Expense {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(groupId, "groupId");
        Objects.requireNonNull(paidBy, "paidBy");
        Objects.requireNonNull(amount, "amount");
        Objects.requireNonNull(kind, "kind");
        splits = List.copyOf(splits);
    }
}
