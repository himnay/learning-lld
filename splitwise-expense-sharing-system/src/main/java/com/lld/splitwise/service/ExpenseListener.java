package com.lld.splitwise.service;

import com.lld.splitwise.model.Expense;

/** Observer: push notifications, emails, activity feed. Called after the group lock is released. */
@FunctionalInterface
public interface ExpenseListener {

    void onLedgerEntry(Expense entry);
}
