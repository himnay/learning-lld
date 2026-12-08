package com.lld.splitwise.model;

public enum ExpenseKind {
    EXPENSE,
    /** A payment from a debtor to a creditor ("settle up"). */
    SETTLEMENT,
    /** Undoes an earlier entry. The ledger is append-only: nothing is ever edited or removed. */
    REVERSAL
}
